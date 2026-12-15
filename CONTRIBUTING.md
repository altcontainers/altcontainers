# Contributing to Altcontainers

Thank you for your interest in contributing to Altcontainers! This document provides guidelines for contributing to the project.

## Code of Conduct

By participating in this project, you agree to maintain a respectful and inclusive environment for all contributors. See [CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md).

## How to Contribute

### Reporting Bugs

If you find a bug, please create an issue with:
- A clear title describing the problem
- Steps to reproduce the issue
- Expected behavior
- Actual behavior
- Java version, OS, and other relevant environment details

### Suggesting Features

We welcome feature suggestions! Please create an issue with:
- A clear title describing the feature
- A detailed description of the proposed feature
- Use cases and benefits
- Any potential drawbacks or alternatives considered

### Submitting Pull Requests

1. Fork the repository
2. Create a feature branch from `main`:
   ```bash
   git checkout -b "feature/your-feature-name"
   ```
3. Make your changes
4. Run tests to ensure all tests pass:
    ```bash
    ./mvnw clean install
    ```
5. Commit your changes with a clear commit message
6. Push to your fork and submit a pull request

## Development Setup

### Prerequisites

- Java 17 or higher
- Maven 3.9+
- A running Docker daemon (the test suite creates real containers and networks)

### Building the Project

```bash
# Clone the repository
git clone https://github.com/altcontainers/altcontainers.git
cd altcontainers

# Build and install
./mvnw clean install
```

### Project Structure

- `core/` - Main library (public API + implementation)
- `reaper/` - Standalone cleanup process launched by `core`
- `examples/` - Example container specs and integration tests driven by [Paramixel](https://www.paramixel.org); see `examples/README.md`
- `assets/` - License header template and PMD ruleset
- `scripts/` - Build, documentation, stress-test, and release scripts
- `website/` - Docusaurus documentation site

### Documentation

The documentation site is a Docusaurus project in `website/`. Building it requires Node.js 20+
(the version declared in `website/package.json`) and npm; the validation scripts also require `jq` and `awk`.

```bash
cd website
npm ci
npm start          # local development server
npm run build      # production build
```

From the repository root, the build script validates documentation versions, sidebar
references, frontmatter, and internal links before building every version:

```bash
./scripts/build-documentation.sh
./scripts/serve-documentation.sh   # build and serve the result locally
```

Documentation publishing is described in [RELEASING.md](RELEASING.md).

## Coding Standards

### Javadoc

Add Javadoc for every public API element, including `@param`, `@return`, and `@throws` where they apply. Follow the existing style in `core/src/main/java` and the engineering standards in `AGENTS.md`.

### Code Formatting

All code must be formatted before committing. The project uses Spotless with Palantir Java Format:

```bash
# Format code (required before committing)
./mvnw spotless:apply

# Check formatting
./mvnw spotless:check
```

### Commit Messages

This project uses conventional commit prefixes:

| Prefix | Usage |
|--------|-------|
| `feature:` | New features |
| `fix:` | Bug fixes |
| `refactor:` | Code refactoring |
| `chore:` | Maintenance tasks |
| `performance:` | Performance improvements |
| `polish:` | Minor improvements |

Dependency updates use a scoped prefix: `chore(deps):` or `fix(deps):`.

### Sign-off

All commits must be signed off to satisfy the [Developer Certificate of Origin (DCO)](DCO.md). Use `git commit -s` to add the sign-off line automatically.

### Key Guidelines

- Follow existing code style and patterns
- Write clear, self-documenting code with meaningful variable names
- Add Javadoc for public APIs, following the existing style in `core/src/main/java`
- Follow the engineering standards in `AGENTS.md`
- Keep methods focused and reasonably sized
- Write unit tests for new functionality

## Testing

### Running Tests

```bash
# Run all tests
./mvnw test

# Tests plus Spotless, PMD, and JaCoCo coverage reporting
./mvnw verify

# Build without running tests
./mvnw clean install -DskipTests -Dparamixel.skipTests=true

# Repeat the test suite to look for flaky tests
./scripts/stress-test.sh 5
```

The test commands (`./mvnw test`, `./mvnw verify`, `./mvnw clean install`, and the stress test)
require a running Docker daemon. To skip tests during a build, pass both `-DskipTests` and
`-Dparamixel.skipTests=true`: Surefire honors `skipTests`, while the Paramixel plugin that runs
the examples honors only `paramixel.skipTests`.

### Writing Tests

- Place library unit tests in the module's `src/test/java/` (JUnit Jupiter + AssertJ)
- Place runnable examples and their Paramixel-driven integration tests in `examples/src/main/java/`
- Use the `@Paramixel.Factory` annotation on static methods that return `Action` trees
- Use descriptive test names and argument names
- Test edge cases and error conditions

## Releasing (Maintainers)

See [RELEASING.md](RELEASING.md).

## Review Process

Pull requests are reviewed by maintainers. To speed up the review process:

1. Ensure all CI checks pass
2. Write clear descriptions of changes
3. Reference related issues
4. Keep changes focused and atomic
5. Be responsive to feedback

## License

By contributing to Altcontainers, you agree that your contributions will be licensed under the Apache License 2.0.

## Questions?

Feel free to open an issue for questions about contributing or the codebase.

---

Copyright (c) 2026-present Douglas Hoard

