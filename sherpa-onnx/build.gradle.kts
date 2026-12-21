// Wraps the prebuilt sherpa-onnx AAR (fetched by scripts/fetch-sherpa.sh) as a project dependency.
configurations.maybeCreate("default")
artifacts.add("default", file("sherpa-onnx-1.13.8.aar"))
