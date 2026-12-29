# ReserveX

ReserveX is an event booking project about a race between two buyers. Both can select A6. When they ask to hold it, only one should get the seat. If the other buyer requested A6 and A7 together, that buyer should get neither seat and a clear way to try again.

**Current stage · M1A** — Nine approved screen designs, three architecture diagrams and a local development environment. The reservation engine, API, database and React application are still ahead.

## Where to look

| Path | Purpose |
| --- | --- |
| [docs/design/](docs/design/) | Follow the customer journey from [discovery](docs/design/01-discovery-desktop.png) to a [seat conflict](docs/design/05-conflict-phone.png) or [checkout](docs/design/06-checkout-desktop.png). |
| [docs/architecture/](docs/architecture/README.md) | Trace the proposed system, reservation sequence and data model. |
| [scripts/toolchain.sh](scripts/toolchain.sh) | Start, test and stop the project’s local Docker environment. |
| [infra/](infra/) | Keep configuration for local infrastructure here. The first file controls VM port forwarding. |
| [.nvmrc](.nvmrc) | Specify the Node.js version used for the project. |

The local project notes include `STATUS.md` for progress, `LEARNING.md` for walkthroughs and `INTERVIEW.md` for practice. The original Stitch prototypes live separately under `.stitch/`.

Next, `api/` will hold Spring Boot and its Maven Wrapper. PostgreSQL will run through Compose in `infra/`. Then `web/` will hold React and TypeScript. Browser and load tests will go in `tests/e2e/` and `tests/load/` when those workflows exist.

## Check the local setup on macOS

Tested on Apple Silicon with Git, Temurin OpenJDK 21, Node.js 24.22.1 with npm, Colima 0.10.3, Docker CLI 29.10.2 and the Homebrew `docker-compose` plugin 5.8.1. The script looks for Node in NVM first, then on the current command path. It selects Java 21 inside the script.

Run these commands from the ReserveX Git root. The first run needs internet access to download the Linux VM image and BusyBox.

```sh
scripts/toolchain.sh start
scripts/toolchain.sh check
scripts/toolchain.sh stop
```

1. **Start** creates or resumes a dedicated Colima VM under `~/.reservex/colima`. It uses two virtual CPUs and 2 GiB of memory. It leaves the Mac home folder unmounted and uses a project-specific [port rule](infra/lima-override.yaml).
2. **Check** compiles and runs a Java 21 class, verifies Node and npm, connects to the Docker engine and runs a disposable container through Compose. Look for `PASS` and confirmation that the container was removed.
3. **Stop** releases the VM’s memory. Its disk and cached image remain for the next run. Use this command after a failed check too.

If the check reports `ReserveX Docker is unavailable`, run the start command and retry. A working Docker command alone only proves the client is installed. The container test also exercises the engine. Run the script directly so the settings stay inside its process.
