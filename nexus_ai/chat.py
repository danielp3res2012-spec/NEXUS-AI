"""Chat de terminal con el modelo entrenado."""
import argparse
import torch

from .model import NexusGPT


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--checkpoint", default="checkpoints/nexus.pt")
    args = parser.parse_args()
    device = "cuda" if torch.cuda.is_available() else "cpu"
    # El archivo debe ser un checkpoint propio y de confianza.
    checkpoint = torch.load(args.checkpoint, map_location=device, weights_only=False)
    vocab = checkpoint["vocab"]
    stoi = {char: i for i, char in enumerate(vocab)}
    itos = {i: char for i, char in enumerate(vocab)}
    cfg = checkpoint["config"]
    model = NexusGPT(len(vocab), **cfg).to(device)
    model.load_state_dict(checkpoint["model"])
    model.eval()
    print("NEXUS AI (prototipo de caracteres). Escribe 'salir' para terminar.")
    while True:
        prompt = input("\nTú: ")
        if prompt.strip().lower() == "salir":
            break
        ids = [stoi.get(char, 0) for char in prompt]
        if not ids:
            ids = [0]
        tokens = torch.tensor([ids], dtype=torch.long, device=device)
        output = model.generate(tokens, max_new_tokens=240)
        answer = "".join(itos[int(i)] for i in output[0].tolist())
        print("NEXUS:", answer[len(prompt):])


if __name__ == "__main__":
    main()
