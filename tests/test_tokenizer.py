import unittest

from nexus_ai.tokenizer import ByteTokenizer


class ByteTokenizerTests(unittest.TestCase):
    def setUp(self):
        self.tokenizer = ByteTokenizer()

    def test_round_trip_spanish_and_emoji(self):
        text = "¡Hola, NEXUS! ¿Qué tal? 🚀"
        self.assertEqual(self.tokenizer.decode(self.tokenizer.encode(text)), text)

    def test_fixed_vocabulary(self):
        self.assertEqual(self.tokenizer.vocab_size, 256)
        self.assertEqual(self.tokenizer.name, "utf8-byte-v1")

    def test_invalid_byte_sequence_is_decoded_safely(self):
        self.assertIn("�", self.tokenizer.decode([255]))

    def test_rejects_out_of_range_ids(self):
        with self.assertRaises(ValueError):
            self.tokenizer.decode([256])


if __name__ == "__main__":
    unittest.main()
