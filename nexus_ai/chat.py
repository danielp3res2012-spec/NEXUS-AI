"""Chat de terminal con un checkpoint de NEXUS AI."""
import argparse
import torch

from .model import NexusGPT
from .tokenizer import ByteTokenizer


def load_checkpoint(path, device):
    try:
        return torch.load(path, map_location=device, weights_only=True)
    except TypeError as exc:
        raise SystemExit(
            "Tu versión de PyTorch no admite carga segura weights_only. "
            "Actualiza PyTorch a 2.2 o posterior."
        ) from exc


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
    checkpoint = load_checkpoint(args.checkpoint, device)
    cfg = checkpoint["config"]
    tokenizer_name = checkpoint.get("tokenizer")
    if tokenizer_name == ByteTokenizer.name:
        tokenizer = ByteTokenizer()
        vocab_size = tokenizer.vocab_size
        encode = tokenizer.encode
        decode = tokenizer.decode
    elif "vocab" in checkpoint:
        # Compatibilidad con checkpoints antiguos carácter por carácter.
        vocab = checkpoint["vocab"]
        stoi = {char: i for i, char in enumerate(vocab)}
        itos = {i: char for i, char in enumerate(vocab)}
        vocab_size = len(vocab)
        encode = lambda text: [stoi.get(char, 0) for char in text]
        decode = lambda ids: "".join(itos.get(int(i), "") for i in ids)
    else:
        raise SystemExit("Formato de checkpoint no reconocido.")

    model = NexusGPT(vocab_size, **cfg).to(device)
    model.load_state_dict(checkpoint["model"])
    model.eval()

    print("NEXUS AI (prototipo experimental). Escribe 'salir' para terminar.")
    while True:
        prompt = input("\nTú: ")
        if prompt.strip().lower() == "salir":
            break
        if not prompt:
            print("Escribe un mensaje para comenzar.")
            continue
        ids = encode(prompt)
        tokens = torch.tensor([ids], dtype=torch.long, device=device)
        output = model.generate(
            tokens, max_new_tokens=args.max_new_tokens,
            temperature=args.temperature, top_k=args.top_k,
        )
        # generate conserva el prompt completo aunque el modelo trunque el contexto.
        new_ids = output[0].tolist()[len(ids):]
        print("NEXUS:", decode(new_ids))


if __name__ == "__main__":
    main()
