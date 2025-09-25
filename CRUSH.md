# Crush Configuration for AndroidScreenRecorder

## Build Commands
- Full build: `./gradlew build`
- Clean build: `./gradlew clean build`
- Assemble APK: `./gradlew assemble`

## Test Commands
- Run all tests: `./gradlew test`
- Run debug unit tests: `./gradlew testDebugUnitTest`
- Run release unit tests: `./gradlew testReleaseUnitTest`
- Run single test class: `./gradlew test --tests="*YourTestClass*"`
- Run single test method: `./gradlew test --tests="*YourTestClass.yourTestMethod*"`

## Lint Commands
- Run lint: `./gradlew lint`
- Run lint on debug: `./gradlew lintDebug`
- Run lint on release: `./gradlew lintRelease`

## Code Style Guidelines

### Java Conventions
- Use 4-space indentation (no tabs)
- Opening braces on same line as declaration
- CamelCase for class names, methods, and variables
- UPPER_CASE for constants
- Private fields prefixed with 'm' (e.g., `mRecorder`)
- One statement per line

### Imports
- Import individual classes, not whole packages
- Group imports: Android SDK, third-party libraries, project classes
- Remove unused imports regularly

### Error Handling
- Always check for null values before using objects
- Use try-catch blocks appropriately for expected exceptions
- Log errors with appropriate log levels (Log.d, Log.w, Log.e)
- Don't ignore exceptions silently

### Project Structure
- Java source files in `app/src/main/java/com/icu/simple/`
- Unit tests in `app/src/test/java/com/icu/simple/`
- Instrumented tests in `app/src/androidTest/java/com/icu/simple/`
- Resources in `app/src/main/res/`
- Assets in `app/src/main/assets/`

### Dependencies
- AndroidAsync for HTTP server functionality
- ExoPlayer for HLS streaming
- JUnit for testing