"""Ajuste supervisado del modelo con pares JSONL instrucción/respuesta."""
import argparse
import hashlib
import json
from pathlib import Path

import torch

from .model import NexusGPT
from .tokenizer import ByteTokenizer


def encode_example(instruction, response, tokenizer, block_size):
    """Devuelve tokens de entrada y objetivos; la pérdida solo cubre la respuesta."""
    if not isinstance(instruction, str) or not instruction.strip():
        raise ValueError("Cada instrucción debe ser texto no vacío.")
    if not isinstance(response, str) or not response.strip():
        raise ValueError("Cada respuesta debe ser texto no vacío.")
    prompt = f"### Instrucción:\n{instruction.strip()}\n### Respuesta:\n"
    answer = response.strip() + "\n\n"
    prompt_ids = tokenizer.encode(prompt)
    all_ids = prompt_ids + tokenizer.encode(answer)
    if len(all_ids) < 2:
        raise ValueError("El ejemplo no contiene suficientes tokens.")
    if len(all_ids) > block_size + 1:
        raise ValueError(
            f"Ejemplo demasiado largo ({len(all_ids)} bytes); "
            f"el máximo es {block_size + 1}. Divide el ejemplo o aumenta block_size."
        )
    inputs = all_ids[:-1]
    targets = all_ids[1:]
    prompt_targets = max(0, len(prompt_ids) - 1)
    targets[:prompt_targets] = [-100] * prompt_targets
    if all(value == -100 for value in targets):
        raise ValueError("La respuesta no aporta tokens entrenables.")
    return inputs, targets


def load_jsonl(path, tokenizer, block_size):
    raw = Path(path).read_bytes()
    try:
        text = raw.decode("utf-8")
    except UnicodeDecodeError as exc:
        raise SystemExit("El archivo JSONL debe estar codificado en UTF-8.") from exc
    examples = []
    for line_number, line in enumerate(text.splitlines(), start=1):
        if not line.strip():
            continue
        try:
            item = json.loads(line)
            inputs, targets = encode_example(
                item["instruction"], item["response"], tokenizer, block_size
            )
        except (json.JSONDecodeError, KeyError, TypeError, ValueError) as exc:
            raise SystemExit(f"Error en la línea {line_number}: {exc}") from exc
        examples.append((inputs, targets))
    if len(examples) < 2:
        raise SystemExit("Se necesitan al menos 2 ejemplos JSONL para separar entrenamiento y validación.")
    return examples, hashlib.sha256(raw).hexdigest()


def make_batch(examples, indices, device):
    selected = [examples[int(index)] for index in indices]
    width = max(len(item[0]) for item in selected)
    x = torch.zeros((len(selected), width), dtype=torch.long)
    y = torch.full((len(selected), width), -100, dtype=torch.long)
    for row, (inputs, targets) in enumerate(selected):
        x[row, :len(inputs)] = torch.tensor(inputs, dtype=torch.long)
        y[row, :len(targets)] = torch.tensor(targets, dtype=torch.long)
    return x.to(device), y.to(device)


def save_sft_checkpoint(path, model, optimizer, config, step, dataset_hash, tokenizer):
    path.parent.mkdir(parents=True, exist_ok=True)
    payload = {
        "format_version": 3,
        "tokenizer": tokenizer.name,
        "model": {key: value.detach().cpu() for key, value in model.state_dict().items()},
        "optimizer": optimizer.state_dict(),
        "config": config,
        "training": {
            "task": "supervised_instruction_finetuning",
            "step": step,
            "dataset_sha256": dataset_hash,
        },
    }
    temporary = path.with_suffix(path.suffix + ".tmp")
    torch.save(payload, temporary)
    temporary.replace(path)


def main():
    parser = argparse.ArgumentParser(description="Ajuste supervisado de NEXUS AI.")
    parser.add_argument("--data", default="data/instrucciones.jsonl")
    parser.add_argument("--init-from", required=True, help="Checkpoint creado por nexus_ai.train")
    parser.add_argument("--out", default="checkpoints/nexus-instruct.pt")
    parser.add_argument("--steps", type=int, default=1000)
    parser.add_argument("--batch-size", type=int, default=8)
    parser.add_argument("--learning-rate", type=float, default=1e-4)
    parser.add_argument("--eval-interval", type=int, default=100)
    parser.add_argument("--save-interval", type=int, default=250)
    parser.add_argument("--seed", type=int, default=42)
    parser.add_argument("--device", choices=("auto", "cpu", "cuda"), default="auto")
    args = parser.parse_args()

    if min(args.steps, args.batch_size, args.eval_interval, args.save_interval) < 1:
        raise SystemExit("steps, batch-size, eval-interval y save-interval deben ser positivos.")
    if args.learning_rate <= 0:
        raise SystemExit("learning-rate debe ser positivo.")
    if args.device == "cuda" and not torch.cuda.is_available():
        raise SystemExit("Solicitaste CUDA, pero PyTorch no detecta una GPU CUDA.")
    device = args.device
    if device == "auto":
        device = "cuda" if torch.cuda.is_available() else "cpu"

    torch.manual_seed(args.seed)
    if device == "cuda":
        torch.cuda.manual_seed_all(args.seed)

    tokenizer = ByteTokenizer()
    examples, dataset_hash = load_jsonl(args.data, tokenizer, block_size=4096)
    split = max(1, int(len(examples) * 0.9))
    if split == len(examples):
        split -= 1
    train_examples, val_examples = examples[:split], examples[split:]

    try:
        checkpoint = torch.load(args.init_from, map_location="cpu", weights_only=True)
    except TypeError as exc:
        raise SystemExit("Se requiere PyTorch 2.2 o posterior para cargar checkpoints de forma segura.") from exc
    if checkpoint.get("tokenizer") != tokenizer.name:
        raise SystemExit("El checkpoint inicial no usa el tokenizador UTF-8 actual.")
    config = checkpoint.get("config")
    if not isinstance(config, dict) or "model" not in checkpoint:
        raise SystemExit("El archivo inicial no parece un checkpoint NEXUS válido.")

    examples, dataset_hash = load_jsonl(args.data, tokenizer, config["block_size"])
    split = max(1, int(len(examples) * 0.9))
    if split == len(examples):
        split -= 1
    train_examples, val_examples = examples[:split], examples[split:]

    model = NexusGPT(tokenizer.vocab_size, **config).to(device)
    model.load_state_dict(checkpoint["model"])
    optimizer = torch.optim.AdamW(model.parameters(), lr=args.learning_rate)
    output = Path(args.out)

    def evaluate():
        model.eval()
        total_loss = 0.0
        total_tokens = 0
        with torch.no_grad():
            for start in range(0, len(val_examples), args.batch_size):
                indices = range(start, min(start + args.batch_size, len(val_examples)))
                x, y = make_batch(val_examples, indices, device)
                _, loss = model(x, y)
                count = int((y != -100).sum().item())
                total_loss += float(loss.item()) * count
                total_tokens += count
        return total_loss / max(total_tokens, 1)

    for step in range(1, args.steps + 1):
        model.train()
        indices = torch.randint(len(train_examples), (args.batch_size,))
        x, y = make_batch(train_examples, indices, device)
        _, loss = model(x, y)
        optimizer.zero_grad(set_to_none=True)
        loss.backward()
        torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
        optimizer.step()

        if step == 1 or step % args.eval_interval == 0 or step == args.steps:
            val_loss = evaluate()
            print(f"paso {step}/{args.steps} | train {loss.item():.4f} | val {val_loss:.4f} | {device}")
        if step % args.save_interval == 0:
            save_sft_checkpoint(output, model, optimizer, config, step, dataset_hash, tokenizer)
            print(f"Checkpoint guardado: {output}")

    save_sft_checkpoint(output, model, optimizer, config, args.steps, dataset_hash, tokenizer)
    print(f"Checkpoint final guardado: {output}")


if __name__ == "__main__":
    main()
