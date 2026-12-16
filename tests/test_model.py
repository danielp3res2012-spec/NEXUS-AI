import unittest

import torch

from nexus_ai.model import NexusGPT


class NexusModelTests(unittest.TestCase):
    def setUp(self):
        torch.manual_seed(7)
        self.model = NexusGPT(
            vocab_size=19, block_size=12, width=16,
            layers=2, heads=4, dropout=0.0,
        )
        self.model.eval()

    def test_forward_returns_expected_shape_and_loss(self):
        tokens = torch.randint(0, 19, (2, 8))
        logits, loss = self.model(tokens, tokens)
        self.assertEqual(tuple(logits.shape), (2, 8, 19))
        self.assertIsNotNone(loss)
        self.assertTrue(torch.isfinite(loss).item())

    def test_generation_adds_requested_tokens(self):
        tokens = torch.randint(0, 19, (1, 5))
        generated = self.model.generate(tokens, max_new_tokens=4, top_k=5)
        self.assertEqual(tuple(generated.shape), (1, 9))

    def test_future_tokens_do_not_change_earlier_logits(self):
        first = torch.tensor([[1, 2, 3, 4]])
        changed = torch.tensor([[1, 2, 17, 18]])
        with torch.no_grad():
            logits_a, _ = self.model(first)
            logits_b, _ = self.model(changed)
        self.assertTrue(torch.allclose(logits_a[:, :2], logits_b[:, :2], atol=1e-6))

    def test_rejects_context_longer_than_block_size(self):
        tokens = torch.randint(0, 19, (1, 13))
        with self.assertRaises(ValueError):
            self.model(tokens)


if __name__ == "__main__":
    unittest.main()
