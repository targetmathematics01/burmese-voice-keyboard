# Upstream work and dependency notices

| Component | Origin | License / distribution |
| --- | --- | --- |
| Base acoustic model | [Meta omniASR-CTC-300M](https://huggingface.co/facebook/omniASR-CTC-300M) | Apache-2.0; full LICENSE and upstream header in LICENSES |
| Portable Torch architecture | Follows [fairseq2 v0.6.0 wav2vec2](https://github.com/facebookresearch/fairseq2/tree/v0.6.0) | MIT; full notice in LICENSES/fairseq2-MIT.txt and architecture source |
| ONNX Runtime | [Microsoft](https://github.com/microsoft/onnxruntime) | MIT; installed separately |
| PyTorch | [PyTorch](https://github.com/pytorch/pytorch) | BSD-style; installed separately for Torch backend |
| NumPy | [NumPy](https://github.com/numpy/numpy) | BSD-3-Clause; installed separately |
| SafeTensors | [Hugging Face](https://github.com/huggingface/safetensors) | Apache-2.0; installed separately for Torch backend |
| SoundFile / libsndfile | [SoundFile](https://github.com/bastibe/python-soundfile) | SoundFile BSD-3-Clause; bundled libsndfile is LGPL-2.1-or-later; installed separately |

The language-model data was converted from Nara's bilingual character ARPA
format to the included portable `NARALM01` representation. This release does
not include KenLM software or require the KenLM runtime. The source corpus and
the model's training data are not distributed in this repository.

Dependency installation retains the licenses supplied by the respective
packages. This table is provenance documentation, not a relicensing of them.
