# GradX for Android

AI-assisted astrophotography gradient removal for Android, based on the GraXpert background-extraction model and ONNX Runtime.

## Features
- Import an image from the device.
- Load a GraXpert-compatible ONNX model.
- Background correction with Subtraction or Division.
- Preview the corrected image and save a PNG to Pictures/GradX.
- GitHub Actions debug APK build.

## Build
Open this project in Android Studio, or run:
`gradle assembleDebug`

The workflow downloads the model during CI. The model is not committed to this repository.

## Important model compatibility note
The ONNX input/output tensor names, tensor layout, normalization constants, and model checksum must match the exact model release. The current Kotlin inference pipeline is an initial integration and must be validated against the upstream GraXpert implementation and real astrophotography test images before treating results as scientifically equivalent.

## License
See [NOTICE.md](NOTICE.md). The application code and the separately licensed model may have different terms.
