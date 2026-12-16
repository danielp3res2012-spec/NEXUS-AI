"""Limpia y deduplica un corpus de texto sin modificar el archivo original."""
import argparse
import unicodedata
from pathlib import Path


def prepare_text(raw: str, min_paragraph_chars: int = 20):
    if min_paragraph_chars < 1:
        raise ValueError("min_paragraph_chars debe ser positivo")
    normalized = unicodedata.normalize("NFC", raw)
    normalized = normalized.replace("\r\n", "\n").replace("\r", "\n")
    paragraphs = []
    seen = set()
    removed_empty = 0
    removed_short = 0
    removed_duplicate = 0

    for part in normalized.split("\n"):
        paragraph = " ".join(part.split())
        if not paragraph:
            removed_empty += 1
            continue
        if len(paragraph) < min_paragraph_chars:
            removed_short += 1
            continue
        key = paragraph.casefold()
        if key in seen:
            removed_duplicate += 1
            continue
        seen.add(key)
        paragraphs.append(paragraph)

    output = "\n\n".join(paragraphs)
    stats = {
        "input_characters": len(raw),
        "output_characters": len(output),
        "paragraphs_kept": len(paragraphs),
        "empty_lines_removed": removed_empty,
        "short_lines_removed": removed_short,
        "duplicate_paragraphs_removed": removed_duplicate,
    }
    return output, stats


def main():
    parser = argparse.ArgumentParser(description="Normaliza y deduplica un corpus UTF-8.")
    parser.add_argument("--input", required=True, help="Archivo de entrada UTF-8")
    parser.add_argument("--output", required=True, help="Nuevo archivo limpio; no sobrescribe la entrada")
    parser.add_argument("--min-paragraph-chars", type=int, default=20)
    args = parser.parse_args()

    source = Path(args.input)
    destination = Path(args.output)
    if not source.is_file():
        raise SystemExit(f"No existe el archivo de entrada: {source}")
    if source.resolve() == destination.resolve():
        raise SystemExit("El archivo de salida debe ser distinto del original.")
    raw = source.read_text(encoding="utf-8")
    cleaned, stats = prepare_text(raw, args.min_paragraph_chars)
    if not cleaned.strip():
        raise SystemExit("No quedó texto después de limpiar. Revisa el corpus o reduce el mínimo.")
    destination.parent.mkdir(parents=True, exist_ok=True)
    destination.write_text(cleaned + "\n", encoding="utf-8")
    print(f"Corpus limpio guardado en: {destination}")
    for key, value in stats.items():
        print(f"{key}: {value}")
    print("Aviso: esta herramienta no comprueba licencias ni detecta todos los datos personales. Revisa el corpus manualmente.")


if __name__ == "__main__":
    main()
