# Error Prone's CLASS-retained IncompatibleModifiers references a javac-only type.
# Apply only to the measurement instrumentation package, never the shipped APK.
-dontwarn javax.lang.model.element.Modifier
