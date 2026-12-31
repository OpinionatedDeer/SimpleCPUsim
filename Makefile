.PHONY: all test clean test-all parity site serve gen checkGenerated \
        runBufferTest runMemoryTest runRegistersTest runYamlTest \
        runMicroOpTest runControlUnitTest runCPUTest runFlagTest runLoaderTest \
        runYamlUtilTest runE2ETest runMachineLoaderTest runExampleTest runWebSessionTest runDataOpTest runAssemblerTest runRef8085Test runDiff8085Test runRef8086Test runDiff8086Test runProgramTest

GRADLE := ./gradlew

all:
	$(GRADLE) build

test: test-all

test-all:
	$(GRADLE) runTest

runBufferTest:
	$(GRADLE) runBufferTest

runMemoryTest:
	$(GRADLE) runMemoryTest

runRegistersTest:
	$(GRADLE) runRegistersTest

runYamlTest:
	$(GRADLE) runYamlTest

runMicroOpTest:
	$(GRADLE) runMicroOpTest

runControlUnitTest:
	$(GRADLE) runControlUnitTest

runCPUTest:
	$(GRADLE) runCPUTest

runFlagTest:
	$(GRADLE) runFlagTest

runLoaderTest:
	$(GRADLE) runLoaderTest

runYamlUtilTest:
	$(GRADLE) runYamlUtilTest

runE2ETest:
	$(GRADLE) runE2ETest

clean:
	$(GRADLE) clean
	rm -rf target/

runMachineLoaderTest:
	$(GRADLE) runMachineLoaderTest

runExampleTest:
	$(GRADLE) runExampleTest

runWebSessionTest:
	$(GRADLE) runWebSessionTest

runDataOpTest:
	$(GRADLE) runDataOpTest

# Same web API trace on the JVM and from the TeaVM build (needs node)
parity:
	$(GRADLE) :web:parity

# Web UI: build the static site into web/build/site, or build and serve it on http://127.0.0.1:8000
site:
	$(GRADLE) :web:site

serve: site
	python3 -m http.server 8000 --bind 127.0.0.1 -d web/build/site

runAssemblerTest:
	$(GRADLE) runAssemblerTest

runRef8085Test:
	$(GRADLE) runRef8085Test

runDiff8085Test:
	$(GRADLE) runDiff8085Test

runRef8086Test:
	$(GRADLE) runRef8086Test

runDiff8086Test:
	$(GRADLE) runDiff8086Test

runProgramTest:
	$(GRADLE) runProgramTest

# Regenerate config/<cpu>/machine.yaml from tools/gen/gen<cpu>.py, or check that they are up to date
gen:
	for f in tools/gen/gen*.py; do python3 $$f || exit 1; done

checkGenerated:
	$(GRADLE) checkGenerated
