.PHONY: all test clean test-all parity \
        runBufferTest runMemoryTest runRegistersTest runYamlTest \
        runMicroOpTest runControlUnitTest runCPUTest runFlagTest runLoaderTest \
        runYamlUtilTest runE2ETest runMachineLoaderTest runExampleTest runWebSessionTest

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

# Same web API trace on the JVM and from the TeaVM build (needs node)
parity:
	$(GRADLE) :web:parity
