import unittest

from nexus_ai.inspect_data import inspect_text


class InspectDataTests(unittest.TestCase):
    def test_counts_utf8_bytes_and_characters(self):
        report = inspect_text("Hola\n\n¡Mundo!")
        self.assertEqual(report["characters"], 13)
        self.assertEqual(report["utf8_bytes"], len("Hola\n\n¡Mundo!".encode("utf-8")))

    def test_detects_duplicate_paragraphs_case_insensitively(self):
        report = inspect_text("Texto repetido\ntexto repetido\nOtro párrafo")
        self.assertEqual(report["duplicate_paragraphs"], 1)
        self.assertEqual(report["unique_paragraphs"], 2)

    def test_empty_text_has_zero_unique_ratio(self):
        report = inspect_text("")
        self.assertEqual(report["unique_ratio"], 0.0)
        self.assertFalse(report["has_enough_bytes_for_block"])

    def test_rejects_invalid_block_size(self):
        with self.assertRaises(ValueError):
            inspect_text("contenido", 1)


if __name__ == "__main__":
    unittest.main()
