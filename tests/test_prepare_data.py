import unittest

from nexus_ai.prepare_data import prepare_text


class PrepareDataTests(unittest.TestCase):
    def test_normalizes_unicode_and_newlines(self):
        text, stats = prepare_text("Cafe\u0301 es útil.\r\n\r\nOtro párrafo suficientemente largo.", min_paragraph_chars=5)
        self.assertIn("Café es útil.", text)
        self.assertIn("\n\n", text)
        self.assertEqual(stats["paragraphs_kept"], 2)

    def test_removes_duplicates_case_insensitively(self):
        text, stats = prepare_text(
            "Este párrafo tiene suficiente longitud.\neste PÁRRAFO tiene suficiente longitud."
        )
        self.assertEqual(text, "Este párrafo tiene suficiente longitud.")
        self.assertEqual(stats["duplicate_paragraphs_removed"], 1)

    def test_removes_short_and_empty_lines(self):
        text, stats = prepare_text("\nOK\nEsta frase sí tiene una longitud suficiente.")
        self.assertEqual(stats["short_lines_removed"], 1)
        self.assertGreaterEqual(stats["empty_lines_removed"], 1)
        self.assertIn("Esta frase", text)

    def test_rejects_invalid_minimum(self):
        with self.assertRaises(ValueError):
            prepare_text("texto", 0)


if __name__ == "__main__":
    unittest.main()
