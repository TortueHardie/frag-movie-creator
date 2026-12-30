"""Exporte le réseau « htdemucs » de Demucs (Meta, licence MIT) en ONNX, pour séparer les morceaux dans Highlights sans Python.

Pour qui publie le modèle seulement : l'application télécharge le fichier déjà fait (`ModelPacks.SONGS`).

    python -m venv .venv
    .venv\\Scripts\\pip install demucs
    .venv\\Scripts\\python outils\\exporter-demucs.py htdemucs-core.onnx

Le fichier ne contient que le réseau ; les transformées de Fourier et l'assemblage des segments sont dans `SongSplitter.kt`.
Entrées : `mix` [1, 2, 343980], `spec` [1, 4, 2048, 336]. Sorties : `spec_out` [1, 4, 4, 2048, 336], `wave_out` [1, 4, 2, 343980].
Les poids d'origine tiennent exactement en demi-précision : le fichier fait 102 Mo sans rien perdre.
Essayé avec demucs 4.1.0 et torch 2.16.0. Un nouveau fichier change d'empreinte : la mettre à jour dans `ModelPacks`.
"""
import hashlib, sys
from pathlib import Path

import torch
import torch.nn as nn
import torch.nn.utils.parametrize as parametrize
from demucs.pretrained import get_model
from torch.onnx._internal.torchscript_exporter import onnx_proto_utils


class Core(nn.Module):
    """Le réseau seul : le spectre est donné, et rendu avant la transformée inverse."""

    def __init__(self, model, length):
        super().__init__()
        self.model, self.length = model, length

    def forward(self, mix, spec):
        kept = {}

        def inverse(z, length=None, scale=0):
            kept["spec"] = z
            return torch.zeros(1, 4, 2, self.length)

        self.model._spec = lambda x: spec
        self.model._magnitude = lambda z: z
        self.model._mask = lambda z, x: x
        self.model._ispec = inverse
        wave = self.model(mix)
        return kept["spec"], wave


class Half(nn.Module):
    def forward(self, x):
        return x.float()


def main():
    out = Path(sys.argv[1] if len(sys.argv) > 1 else "htdemucs-core.onnx")
    model = get_model("htdemucs").models[0].eval()
    length = int(model.segment * model.samplerate)
    mix = torch.randn(1, 2, length) * 0.1
    with torch.no_grad():
        spec = model._magnitude(model._spec(mix))
        core = Core(model, length)
        expected = core(mix, spec)
        for module in list(model.modules()):
            for name, p in list(module.named_parameters(recurse=False)):
                if p.numel() > 1000:
                    parametrize.register_parametrization(module, name, Half(), unsafe=True)
                    module.parametrizations[name].original = nn.Parameter(p.half(), requires_grad=False)
        assert all(torch.equal(a, b) for a, b in zip(core(mix, spec), expected)), "la demi-précision change le résultat"
        torch.backends.mha.set_fastpath_enabled(False)
        # Étape qui n'ajoute que des fonctions onnxscript (aucune ici) et demande le paquet onnx : sautée.
        onnx_proto_utils._add_onnxscript_fn = lambda proto, opsets: proto
        torch.onnx.export(core, (mix, spec), str(out), input_names=["mix", "spec"], output_names=["spec_out", "wave_out"],
                          opset_version=17, dynamo=False, do_constant_folding=False)
    data = out.read_bytes()
    print(out, len(data), "octets", hashlib.sha256(data).hexdigest())


main()
