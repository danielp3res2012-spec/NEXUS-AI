"""Tokenizador UTF-8 por bytes: vocabulario fijo y compatible con cualquier idioma."""


class ByteTokenizer:
    """Codifica texto como bytes UTF-8 (IDs entre 0 y 255).

    Es simple y determinista, pero menos eficiente que BPE/SentencePiece.
    """

    name = "utf8-byte-v1"
    vocab_size = 256

    def encode(self, text: str) -> list[int]:
        if not isinstance(text, str):
            raise TypeError("El texto debe ser str")
        return list(text.encode("utf-8"))

    def decode(self, token_ids) -> str:
        values = []
        for token_id in token_ids:
            value = int(token_id)
            if not 0 <= value < self.vocab_size:
                raise ValueError(f"ID de token fuera de rango: {value}")
            values.append(value)
        return bytes(values).decode("utf-8", errors="replace")
