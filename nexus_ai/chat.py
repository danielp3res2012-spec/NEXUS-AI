"""Chat de terminal con el modelo entrenado."""
import argparse
import torch

from .model import NexusGPT


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--checkpoint", default="checkpoints/nexus.pt")
    parser.add_argument("--max-new-tokens", type=int, default=180)
    parser.add_argument("--temperature", type=float, default=0.8)
    parser.add_argument("--top-k", type=int, default=40)
    args = parser.parse_args()
    if args.max_new_tokens < 1 or args.temperature <= 0 or args.top_k < 0:
        raise SystemExit("Parámetros de generación no válidos.")

    device = "cuda" if torch.cuda.is_available() else "cpu"
    try:
        # weights_only evita deserializar objetos Python arbitrarios.
        checkpoint = torch.load(
            args.checkpoint, map_location=device, weights_only=True
        )
    except TypeError:
        raise SystemExit(
            "Esta versión de PyTorch no admite carga segura weights_only. "
            "Actualiza PyTorch a 2.2 o posterior."
        )
    vocab = checkpoint["vocab"]
    stoi = {char: i for i, char in enumerate(vocab)}
    itos = {i: char for i, char in enumerate(vocab)}
    cfg = checkpoint["config"]
    model = NexusGPT(len(vocab), **cfg).to(device)
    model.load_state_dict(checkpoint["model"])
    model.eval()

    print("NEXUS AI (prototipo experimental). Escribe 'salir' para terminar.")
    while True:
        prompt = input("\nTú: ")
        if prompt.strip().lower() == "salir":
            break
        ids = [stoi.get(char, 0) for char in prompt]
        if not ids:
            ids = [0]
        tokens = torch.tensor([ids], dtype=torch.long, device=device)
        output = model.generate(
            tokens, max_new_tokens=args.max_new_tokens,
            temperature=args.temperature, top_k=args.top_k,
        )
        answer = "".join(itos[int(i)] for i in output[0].tolist())
        context_chars = min(len(ids), model.block_size)
        print("NEXUS:", answer[context_chars:])


if __name__ == "__main__":
    main()
