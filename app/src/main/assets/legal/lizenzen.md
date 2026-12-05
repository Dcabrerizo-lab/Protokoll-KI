# Open-Source-Lizenzen

Protokoll KI verwendet die folgenden freien Komponenten und KI-Modelle. Wir danken allen Beteiligten. Die vollständigen Lizenztexte finden Sie unter den jeweils genannten Adressen.

## KI-Modelle
- Qwen3 4B Instruct 2507 und Qwen3 8B, Alibaba Cloud (Qwen Team): Apache License 2.0, huggingface.co/Qwen
- Qwen2.5 1.5B Instruct, Alibaba Cloud (Qwen Team): Apache License 2.0, huggingface.co/Qwen
- GGUF-Umwandlungen: Qwen Team und Unsloth AI, Apache License 2.0
- NVIDIA Parakeet TDT 0.6B v3: Creative Commons Attribution 4.0 (CC BY 4.0), huggingface.co/nvidia/parakeet-tdt-0.6b-v3. Für die App in das ONNX-Format umgewandelt (sherpa-onnx, int8).
- PP-OCRv6 tiny (Texterkennung auf Fotos), PaddlePaddle Authors (PaddleOCR): Apache License 2.0, github.com/PaddlePaddle/PaddleOCR. ONNX-Fassung aus onnxocr, Apache License 2.0.
- pyannote segmentation 3.0, Hervé Bredin / pyannote: MIT License, huggingface.co/pyannote/segmentation-3.0. In das ONNX-Format umgewandelt.
- WeSpeaker ResNet34-LM (VoxCeleb), WeNet Open Source Community: Creative Commons Attribution 4.0 (CC BY 4.0), github.com/wenet-e2e/wespeaker
- 3D-Speaker CAM++ (VoxCeleb, Sprechererkennung), Alibaba (modelscope/3D-Speaker): Apache License 2.0, github.com/modelscope/3D-Speaker. ONNX-Fassung aus sherpa-onnx.
- DPDFNet (Sprachverbesserung bei Lärm, optional), Ceva: Apache License 2.0. ONNX-Fassung aus sherpa-onnx.
- OpenAI Whisper small (Zusatzpakete „Fachbegriffe genauer“ und „Sprachpaket“) und Whisper large-v3-turbo (nur PC, „Fachbegriffe genauer“): MIT License, github.com/openai/whisper. In das ONNX-Format umgewandelt (sherpa-onnx, int8).
- Silero VAD (nur PC, Spracherkennung von Pausen): MIT License, github.com/snakers4/silero-vad

## Programmbibliotheken (Android, iPhone und PC)
- llama.cpp und ggml, Georgi Gerganov und Mitwirkende: MIT License, github.com/ggml-org/llama.cpp
- sherpa-onnx, Next-gen Kaldi / k2-fsa: Apache License 2.0, github.com/k2-fsa/sherpa-onnx
- ONNX Runtime, Microsoft: MIT License, github.com/microsoft/onnxruntime
- kaldi-native-fbank, k2-fsa: Apache License 2.0
- cryptography (Teamarbeit, geschützter Modus; App: Android-eigene Verschlüsselung), Python Cryptographic Authority: Apache License 2.0 oder BSD 3-Clause License

## Nur Android-App
- Android Jetpack (AndroidX, Jetpack Compose, Material 3, Material Icons), Google: Apache License 2.0
- Kotlin und kotlinx.coroutines, JetBrains: Apache License 2.0
- Apache Commons Compress, Apache Software Foundation: Apache License 2.0
- PdfBox-Android, Tom Roush (nach Apache PDFBox): Apache License 2.0

## Nur PC-Programm
- Python, Python Software Foundation: PSF License
- NumPy: BSD 3-Clause License
- PyAV: BSD 3-Clause License; enthält FFmpeg, FFmpeg-Projekt: GNU LGPL 2.1 oder neuer. Die FFmpeg-Bibliotheken liegen als eigene Dateien im Programmordner und können ausgetauscht werden; den Quelltext erhalten Sie unter ffmpeg.org oder auf Anfrage beim Anbieter.
- python-docx: MIT License
- fpdf2: GNU LGPL 3.0. Liegt als eigenständiges Modul bei und kann ausgetauscht werden; Quelltext unter github.com/py-pdf/fpdf2.
- sounddevice: MIT License; PortAudio: MIT License
- soundcard: BSD 3-Clause License (Systemton-Aufnahme für Online-Besprechungen); cffi: MIT License
- pywebview: BSD 3-Clause License (Windows-Fenster); Microsoft Edge WebView2
- psutil: BSD 3-Clause License
- RapidFuzz (Abgleich von Fachbegriffen), Max Bachmann: MIT License
- PyInstaller-Bootloader: GPL 2.0 mit Ausnahme für die Weitergabe gebündelter Programme
- DejaVu-Schriften: Bitstream Vera / Arev Fonts License (frei, auch kommerziell)
- Inno Setup (Windows-Installer), Jordan Russell und Martijn Laan: Inno Setup License

## Nur Hausserver
- segno (QR-Code zum Koppeln), Lars Heuer: BSD 3-Clause License
- Playwright (Meeting-Bot, optional), Microsoft: Apache License 2.0; der damit installierte Browser Chromium, The Chromium Authors: BSD 3-Clause License und weitere freie Lizenzen (chromium.googlesource.com)

## Lizenzhinweise
Apache License 2.0: www.apache.org/licenses/LICENSE-2.0
MIT License: opensource.org/license/mit
CC BY 4.0: creativecommons.org/licenses/by/4.0
GNU LGPL: www.gnu.org/licenses/lgpl
BSD 3-Clause License: opensource.org/license/bsd-3-clause
