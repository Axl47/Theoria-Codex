"""Writes the tiny description fixture models that app device tests download instead of the real CLIP towers.

The image model maps a picture to its red, green and blue contrast; the text model maps a phrase whose first word is
"red", "green" or "blue" to the same direction. Both keep the real towers' input and output shapes, so the app runs
them unchanged. Run with the converter environment from the staged description bundle:

    uv run --project <bundle>/build python scripts/description_fixture_models.py <output-dir>
"""
import sys
from pathlib import Path

import litert_torch
import torch

DIMENSIONS = 512
COLOUR_TOKENS = (736, 1901, 1746)


def directions(features: torch.Tensor) -> torch.Tensor:
    padded = torch.cat([features, torch.full((1, 1), 0.01), torch.zeros(1, DIMENSIONS - features.shape[1] - 1)], dim=1)
    return padded / padded.norm(dim=1, keepdim=True)


class Image(torch.nn.Module):
    def __init__(self):
        super().__init__()
        self.register_buffer("contrast", torch.tensor([[1.0, -0.5, -0.5], [-0.5, 1.0, -0.5], [-0.5, -0.5, 1.0]]))

    def forward(self, pixels):
        return directions(pixels.mean(dim=(2, 3)) @ self.contrast)


class Text(torch.nn.Module):
    def __init__(self):
        super().__init__()
        self.register_buffer("colours", torch.tensor([COLOUR_TOKENS], dtype=torch.int32))

    def forward(self, ids):
        return directions((ids[:, 1:2] == self.colours).float())


def main(out: Path):
    out.mkdir(parents=True, exist_ok=True)
    litert_torch.convert(Image().eval(), (torch.zeros(1, 3, 224, 224),)).export(str(out / "clip-vit-b32-laion2b.image.int8.tflite"))
    litert_torch.convert(Text().eval(), (torch.zeros(1, 77, dtype=torch.int32),)).export(str(out / "clip-vit-b32-laion2b.text.int8.tflite"))


if __name__ == "__main__":
    main(Path(sys.argv[1]))
