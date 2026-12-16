"""Entrena NEXUS GPT desde pesos aleatorios usando un corpus UTF-8."""
import argparse
import json
from pathlib import Path

import torch

from .model import NexusGPT


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--data", default="data/entrenamiento.txt")
    parser.add_argument("--steps", type=int, default=2000)
    parser.add_argument("--batch-size", type=int, default=32)
    parser.add_argument("--block-size", type=int, default=128)
    parser.add_argument("--learning-rate", type=float, default=3e-4)
    parser.add_argument("--out", default="checkpoints/nexus.pt")
    args = parser.parse_args()

    path = Path(args.data)
    if not path.is_file():
        raise SystemExit(f"No existe el corpus: {path}")
    text = path.read_text(encoding="utf-8")
    if len(text) < args.block_size + 2:
        raise SystemExit("El corpus es demasiado corto para block_size; añade más texto.")

    vocab = ["<unk>"] + sorted(set(text))
    stoi = {char: i for i, char in enumerate(vocab)}
    encoded = torch.tensor([stoi[c] for c in text], dtype=torch.long)
    split = max(args.block_size + 1, int(len(encoded) * 0.9))
    train_data = encoded[:split]
    val_data = encoded[split:] if len(encoded) - split > args.block_size else train_data

    device = "cuda" if torch.cuda.is_available() else "cpu"
    model = NexusGPT(len(vocab), block_size=args.block_size).to(device)
    optimizer = torch.optim.AdamW(model.parameters(), lr=args.learning_rate)

    def batch(source):
        max_start = len(source) - args.block_size - 1
        starts = torch.randint(max_start + 1, (args.batch_size,))
        x = torch.stack([source[i:i + args.block_size] for i in starts]).to(device)
        y = torch.stack([source[i + 1:i + args.block_size + 1] for i in starts]).to(device)
        return x, y

    for step in range(1, args.steps + 1):
        model.train()
        x, y = batch(train_data)
        _, loss = model(x, y)
        optimizer.zero_grad(set_to_none=True)
        loss.backward()
        torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
        optimizer.step()
        if step == 1 or step % 100 == 0:
            model.eval()
            with torch.no_grad():
                vx, vy = batch(val_data)
                _, val_loss = model(vx, vy)
            print(f"paso {step}/{args.steps} | train {loss.item():.4f} | val {val_loss.item():.4f} | {device}")

    output = Path(args.out)
    output.parent.mkdir(parents=True, exist_ok=True)
    torch.save({
        "model": model.cpu().state_dict(),
        "vocab": vocab,
        "config": {"block_size": args.block_size, "width": 128, "layers": 4, "heads": 4, "dropout": 0.1},
    }, output)
    print(f"Modelo guardado en {output}")


if __name__ == "__main__":
    main()
