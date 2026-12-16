"""Audita un corpus de texto sin mostrar ni modificar su contenido."""
import argparse
from pathlib import Path


def inspect_text(raw: str, block_size: int = 128):
    if block_size < 2:
        raise ValueError("block_size debe ser >= 2")
    paragraphs = [part.strip() for part in raw.splitlines() if part.strip()]
    normalized = [ " ".join(part.split()).casefold() for part in paragraphs ]
    unique = set(normalized)
    byte_count = len(raw.encode("utf-8"))
    duplicate_count = len(normalized) - len(unique)
    return {
        "characters": len(raw),
        "utf8_bytes": byte_count,
        "paragraphs": len(paragraphs),
        "unique_paragraphs": len(unique),
        "duplicate_paragraphs": duplicate_count,
        "unique_ratio": (len(unique) / len(normalized)) if normalized else 0.0,
        "replacement_characters": raw.count("\ufffd"),
        "has_enough_bytes_for_block": byte_count > block_size + 1,
        "recommended_validation_bytes_minimum": block_size + 1,
    }


def main():
    parser = argparse.ArgumentParser(description="Revisa el tamaño y la calidad básica de un corpus.")
    parser.add_argument("--data", default="data/entrenamiento.txt")
    parser.add_argument("--block-size", type=int, default=128)
    args = parser.parse_args()
    if args.block_size < 2:
        raise SystemExit("--block-size debe ser >= 2.")
    path = Path(args.data)
    if not path.is_file():
        raise SystemExit(f"No existe el archivo: {path}")
    try:
        raw = path.read_text(encoding="utf-8")
    except UnicodeDecodeError as exc:
        raise SystemExit("El archivo no es UTF-8 válido. Guárdalo con codificación UTF-8.") from exc
    if not raw.strip():
        raise SystemExit("El archivo está vacío.")
    report = inspect_text(raw, args.block_size)
    print("INFORME DEL CORPUS (no se muestra su contenido)")
    for key, value in report.items():
        print(f"{key}: {value}")
    if report["utf8_bytes"] < 10_000:
        print("AVISO: el corpus es muy pequeño para entrenar un modelo conversacional útil.")
    if report["duplicate_paragraphs"]:
        print("AVISO: hay párrafos repetidos; considera ejecutar prepare_data.")
    if report["replacement_characters"]:
        print("AVISO: aparecen caracteres de reemplazo; revisa la codificación original.")
    print("RECOMENDACIÓN: añade contenido variado, correcto y autorizado; reserva otro archivo para evaluación.")


if __name__ == "__main__":
    main()
