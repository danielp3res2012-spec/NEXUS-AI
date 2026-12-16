"""Evalúa un checkpoint byte-level en un corpus de prueba separado."""
import argparse
import math
from pathlib import Path

import torch

from .model import NexusGPT
from .tokenizer import ByteTokenizer


def main():
    parser = argparse.ArgumentParser(description="Evalúa NEXUS AI en texto no usado para entrenar.")
    parser.add_argument("--checkpoint", default="checkpoints/nexus.pt")
    parser.add_argument("--data", required=True, help="Archivo UTF-8 de evaluación separado")
    parser.add_argument("--device", choices=("auto", "cpu", "cuda"), default="auto")
    args = parser.parse_args()

    device = args.device
    if device == "auto":
        device = "cuda" if torch.cuda.is_available() else "cpu"
    if device == "cuda" and not torch.cuda.is_available():
        raise SystemExit("CUDA no está disponible.")

    try:
        checkpoint = torch.load(args.checkpoint, map_location=device, weights_only=True)
    except TypeError as exc:
        raise SystemExit("Actualiza PyTorch a 2.2 o posterior para cargar checkpoints de forma segura.") from exc
    if checkpoint.get("tokenizer") != ByteTokenizer.name:
        raise SystemExit("Este evaluador requiere un checkpoint nuevo con tokenizador UTF-8 por bytes.")

    path = Path(args.data)
    if not path.is_file():
        raise SystemExit(f"No existe el archivo de evaluación: {path}")
    tokenizer = ByteTokenizer()
    ids = tokenizer.encode(path.read_text(encoding="utf-8"))
    cfg = checkpoint["config"]
    block = cfg["block_size"]
    if len(ids) <= block:
        raise SystemExit(f"El corpus de evaluación debe tener más de {block} bytes.")

    model = NexusGPT(tokenizer.vocab_size, **cfg).to(device)
    model.load_state_dict(checkpoint["model"])
    model.eval()

    total_loss = 0.0
    total_tokens = 0
    data = torch.tensor(ids, dtype=torch.long)
    with torch.no_grad():
        for start in range(0, len(data) - block, block):
            x = data[start:start + block].unsqueeze(0).to(device)
            y = data[start + 1:start + block + 1].unsqueeze(0).to(device)
            _, loss = model(x, y)
            total_loss += float(loss.item()) * y.numel()
            total_tokens += y.numel()

    mean_loss = total_loss / total_tokens
    try:
        perplexity = math.exp(mean_loss)
    except OverflowError:
        perplexity = float("inf")
    print(f"tokens evaluados: {total_tokens}")
    print(f"loss: {mean_loss:.4f}")
    print(f"perplejidad: {perplexity:.4f}")
    print("Nota: estas métricas predicen bytes y no miden por sí solas la calidad conversacional.")


if __name__ == "__main__":
    main()
