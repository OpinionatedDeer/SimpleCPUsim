.PHONY: all run run-ui test clean test-all \
        runBufferTest runMemoryTest runRegistersTest runYamlTest \
        runMicroOpTest runControlUnitTest runCPUTest runCPUGUITest runFlagTest runLoaderTest \
        runYamlUtilTest runE2ETest

GRADLE := ./gradlew

all:
	$(GRADLE) build

run:
	$(GRADLE) run

run-ui:
	$(GRADLE) run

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

runCPUGUITest:
	$(GRADLE) runCPUGUITest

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
