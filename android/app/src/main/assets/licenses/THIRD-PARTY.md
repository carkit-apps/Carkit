# Libraries inside Carkit

The APK contains these libraries, unchanged. All of them are under the Apache License 2.0; its text is in
[Apache-2.0.txt](Apache-2.0.txt), and both files are inside the APK too (`assets/licenses`).

| Library | Version | From |
|---|---|---|
| gRPC-Java (api, context, core, okhttp, util) | 1.62.2 | The gRPC Authors, https://github.com/grpc/grpc-java |
| Okio | 3.4.0 | Square, Inc., https://github.com/square/okio |
| Guava, failureaccess | 32.1.3-android, 1.0.1 | Google, https://github.com/google/guava |
| Gson | 2.10.1 | Google, https://github.com/google/gson |
| PerfMark | 0.26.0 | Google and the PerfMark authors, https://github.com/perfmark/perfmark |
| Kotlin standard library | 1.8.0 | JetBrains, https://github.com/JetBrains/kotlin |

Only used to build or test: Gradle (its wrapper is in `android/gradle`, Apache License 2.0), JUnit 4 (Eclipse Public
License 1.0).

gRPC-Java's okhttp part contains code from OkHttp (Square, Inc., Apache License 2.0).
