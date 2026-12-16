import tempfile
import unittest
from pathlib import Path

import torch

from nexus_ai.model import NexusGPT
from nexus_ai.tokenizer import ByteTokenizer
from nexus_ai.train import save_checkpoint


class TrainingCheckpointTests(unittest.TestCase):
    def test_checkpoint_is_safe_to_reload_and_has_resume_state(self):
        config = {
            "block_size": 8, "width": 16, "layers": 1,
            "heads": 4, "dropout": 0.0,
        }
        model = NexusGPT(ByteTokenizer.vocab_size, **config)
        optimizer = torch.optim.AdamW(model.parameters(), lr=1e-3)
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "nexus.pt"
            save_checkpoint(
                path, model, optimizer, ByteTokenizer(), config,
                {"step": 12, "corpus_sha256": "test-hash"},
            )
            self.assertTrue(path.is_file())
            self.assertFalse(path.with_suffix(".pt.tmp").exists())
            checkpoint = torch.load(path, map_location="cpu", weights_only=True)
            self.assertEqual(checkpoint["training"]["step"], 12)
            self.assertIn("optimizer", checkpoint)
            self.assertIn("torch_rng_state", checkpoint)
            self.assertEqual(checkpoint["tokenizer"], ByteTokenizer.name)


if __name__ == "__main__":
    unittest.main()
