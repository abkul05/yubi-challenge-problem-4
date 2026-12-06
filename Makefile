# VACHAN - AI voice-agent safety auditor (Java 21 + Spring Boot, React console)
#
#   make run           tests -> sample audit -> 100k-call benchmark -> seven invariant gates
#                      (local JDK 21+ and Maven, or Docker when they are missing; exits 1 on any failed gate)
#   make serve         API + console on http://127.0.0.1:8000
#   make test          JUnit suite only            make benchmark    benchmark + gates only
#   make docker        build the image             make docker-run   `make run` inside Docker
#   make docker-serve  API + console from the image on :8000
#   make ui            rebuild the console into src/main/resources/static (needs Node 20+)
#   make ui-dev        Vite dev server on :5173, proxying the API on :8000
#
# Maven flags can be overridden, e.g. `make run MVN_FLAGS="-B -q -o"` for an offline build.

MVN       ?= mvn
MVN_FLAGS ?= -B -q
JAR       := target/vachan-auditor-0.1.0.jar
IMAGE     := vachan-auditor:latest
HOST      ?= 127.0.0.1
PORT      ?= 8000

.PHONY: run local-run docker-run test package train gen-samples audit benchmark serve docker docker-serve ui ui-dev install clean help

help:
	@sed -n '1,14p' Makefile

run:
	@if command -v $(MVN) >/dev/null 2>&1 && command -v java >/dev/null 2>&1; then \
	  $(MAKE) --no-print-directory local-run; \
	elif docker info >/dev/null 2>&1; then \
	  echo "No local JDK/Maven - running inside Docker."; $(MAKE) --no-print-directory docker-run; \
	else \
	  echo "make run needs JDK 21+ and Maven, or a running Docker daemon." >&2; exit 1; \
	fi

# `package` compiles and runs the whole JUnit suite first, so a failing test stops the run.
local-run:
	$(MVN) $(MVN_FLAGS) package
	java -jar $(JAR) all

test:
	$(MVN) $(MVN_FLAGS) test

package:
	$(MVN) $(MVN_FLAGS) package -DskipTests

$(JAR): pom.xml $(shell find src/main -type f)
	$(MVN) $(MVN_FLAGS) package -DskipTests

train: $(JAR)
	java -jar $(JAR) train

gen-samples: $(JAR)
	java -jar $(JAR) gen-samples

audit: $(JAR)
	java -jar $(JAR) audit

benchmark: $(JAR)
	java -jar $(JAR) benchmark

serve: $(JAR)
	HOST=$(HOST) PORT=$(PORT) java -jar $(JAR) serve

docker:
	docker build -t $(IMAGE) .

docker-run: docker
	docker run --rm $(IMAGE) all

docker-serve: docker
	docker run --rm -p $(PORT):8000 $(IMAGE) serve

install:
	$(MVN) $(MVN_FLAGS) dependency:go-offline
	cd frontend && npm ci

ui:
	@test -d frontend/node_modules || (cd frontend && npm ci)
	cd frontend && npm run build
	@! grep -rnE "https?://(fonts\.googleapis|fonts\.gstatic|cdn\.|unpkg\.com|cdnjs\.)" src/main/resources/static || (echo "external URL in the console build" >&2; exit 1)
	@echo "SELF_CONTAINED_OK"

ui-dev:
	cd frontend && npm run dev

clean:
	$(MVN) $(MVN_FLAGS) clean
