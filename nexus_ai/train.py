"""Entrena NEXUS GPT desde pesos aleatorios usando un corpus UTF-8."""
import argparse
from pathlib import Path

import torch

from .model import NexusGPT
from .tokenizer import ByteTokenizer


def main():
    parser = argparse.ArgumentParser(description="Entrena el prototipo NEXUS AI.")
    parser.add_argument("--data", default="data/entrenamiento.txt")
    parser.add_argument("--steps", type=int, default=2000)
    parser.add_argument("--batch-size", type=int, default=32)
    parser.add_argument("--block-size", type=int, default=128)
    parser.add_argument("--learning-rate", type=float, default=3e-4)
    parser.add_argument("--eval-interval", type=int, default=100)
    parser.add_argument("--seed", type=int, default=42)
    parser.add_argument("--device", choices=("auto", "cpu", "cuda"), default="auto")
    parser.add_argument("--out", default="checkpoints/nexus.pt")
    args = parser.parse_args()

    if args.steps < 1 or args.batch_size < 1 or args.block_size < 2:
        raise SystemExit("steps y batch-size deben ser positivos; block-size debe ser >= 2.")
    if args.eval_interval < 1 or args.learning_rate <= 0:
        raise SystemExit("eval-interval y learning-rate deben ser positivos.")
    if args.device == "cuda" and not torch.cuda.is_available():
        raise SystemExit("Solicitaste CUDA, pero PyTorch no detecta una GPU CUDA.")

    torch.manual_seed(args.seed)
    if torch.cuda.is_available():
        torch.cuda.manual_seed_all(args.seed)

    path = Path(args.data)
    if not path.is_file():
        raise SystemExit(f"No existe el corpus: {path}")
    corpus = path.read_text(encoding="utf-8")
    if not corpus.strip():
        raise SystemExit("El corpus está vacío.")

    tokenizer = ByteTokenizer()
    split_chars = int(len(corpus) * 0.9)
    train_ids = tokenizer.encode(corpus[:split_chars])
    val_ids = tokenizer.encode(corpus[split_chars:])
    if len(train_ids) < args.block_size + 1:
        raise SystemExit(
            "El corpus es demasiado corto para este block-size. "
            "Añade datos o reduce --block-size."
        )
    train_data = torch.tensor(train_ids, dtype=torch.long)
    val_data = torch.tensor(val_ids, dtype=torch.long)
    if len(val_data) <= args.block_size:
        val_data = train_data
        print("Aviso: corpus corto; se usará el segmento de entrenamiento para evaluar.")

    device = args.device
    if device == "auto":
        device = "cuda" if torch.cuda.is_available() else "cpu"
    model = NexusGPT(tokenizer.vocab_size, block_size=args.block_size).to(device)
    optimizer = torch.optim.AdamW(model.parameters(), lr=args.learning_rate)

    def batch(source):
        max_start = len(source) - args.block_size - 1
        if max_start < 0:
            raise ValueError("No hay suficientes bytes para crear un lote.")
        starts = torch.randint(max_start + 1, (args.batch_size,))
        x = torch.stack([source[int(i):int(i) + args.block_size] for i in starts]).to(device)
        y = torch.stack([source[int(i) + 1:int(i) + args.block_size + 1] for i in starts]).to(device)
        return x, y

    for step in range(1, args.steps + 1):
        model.train()
        x, y = batch(train_data)
        _, loss = model(x, y)
        optimizer.zero_grad(set_to_none=True)
        loss.backward()
        torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
        optimizer.step()

        if step == 1 or step % args.eval_interval == 0 or step == args.steps:
            model.eval()
            with torch.no_grad():
                vx, vy = batch(val_data)
                _, val_loss = model(vx, vy)
            print(
                f"paso {step}/{args.steps} | "
                f"train {loss.item():.4f} | val {val_loss.item():.4f} | {device}"
            )

    output = Path(args.out)
    output.parent.mkdir(parents=True, exist_ok=True)
    torch.save({
        "format_version": 2,
        "tokenizer": tokenizer.name,
        "model": model.cpu().state_dict(),
        "config": {
            "block_size": args.block_size, "width": 128, "layers": 4,
            "heads": 4, "dropout": 0.1,
        },
        "training": {
            "steps": args.steps, "seed": args.seed,
            "learning_rate": args.learning_rate, "device": device,
            "corpus_bytes": len(tokenizer.encode(corpus)),
        },
    }, output)
    print(f"Modelo guardado en {output}")


if __name__ == "__main__":
    main()
