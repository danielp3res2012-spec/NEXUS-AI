import tempfile
import unittest
from pathlib import Path

from nexus_ai.finetune import encode_example, load_jsonl
from nexus_ai.tokenizer import ByteTokenizer


class FineTuneDataTests(unittest.TestCase):
    def test_prompt_targets_are_masked_and_answer_targets_remain(self):
        tokenizer = ByteTokenizer()
        inputs, targets = encode_example("¿Qué eres?", "Soy NEXUS.", tokenizer, 256)
        prompt = tokenizer.encode("### Instrucción:\n¿Qué eres?\n### Respuesta:\n")
        self.assertEqual(len(inputs), len(targets))
        self.assertTrue(all(value == -100 for value in targets[:len(prompt) - 1]))
        self.assertTrue(any(value != -100 for value in targets))

    def test_long_example_is_rejected(self):
        with self.assertRaises(ValueError):
            encode_example("x" * 100, "respuesta", ByteTokenizer(), 32)

    def test_load_jsonl_hashes_and_parses_examples(self):
        content = (
            '{"instruction":"Saluda","response":"Hola"}\n'
            '{"instruction":"Despídete","response":"Adiós"}\n'
        )
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "datos.jsonl"
            path.write_text(content, encoding="utf-8")
            examples, digest = load_jsonl(path, ByteTokenizer(), 256)
        self.assertEqual(len(examples), 2)
        self.assertEqual(len(digest), 64)

    def test_invalid_jsonl_reports_line(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "datos.jsonl"
            path.write_text('{"instruction":"solo"}\n', encoding="utf-8")
            with self.assertRaises(SystemExit):
                load_jsonl(path, ByteTokenizer(), 256)


if __name__ == "__main__":
    unittest.main()
