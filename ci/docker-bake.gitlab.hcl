# We use Docker Bake to build the images because if we just call docker buildx on CI several times
# the build result of the base image won't be reused for building the emulator image and each emulator
# image will rebuild the base one. This happens because on CI there are many Docker BuildKit
# workers that don't share the results of the prior build steps.
# https://datadoghq.atlassian.net/wiki/spaces/~71202032cb1cdcbaa14046a54f6517b3ac1c84/pages/7477232349/BuildKit+remote+driver+design+choices+and+staging+evidence
variable "CI_IMAGE_DOCKER" {
  default = "dd-sdk-android:ci-local"
}

variable "CI_EMULATOR_IMAGE_PREFIX" {
  default = "dd-sdk-android:emulator-local"
}

group "default" {
  targets = ["ci", "emulator"]
}

target "_common" {
  context    = "ci"
  dockerfile = "Dockerfile.gitlab"
  platforms  = ["linux/amd64"]
}

target "ci" {
  inherits = ["_common"]
  target   = "ci-base"
  tags     = [CI_IMAGE_DOCKER]
}

target "emulator-base" {
  inherits = ["_common"]
  target   = "emulator-base"
  contexts = { ci-base = "target:ci" }
  output   = ["type=cacheonly"]
}

target "emulator" {
  inherits = ["_common"]
  matrix   = { api = ["23", "28", "37"] }
  name     = "emulator-api${api}"
  target   = "emulator-api${api}"
  contexts = { emulator-base = "target:emulator-base" }
  tags     = ["${CI_EMULATOR_IMAGE_PREFIX}-api${api}"]
}
