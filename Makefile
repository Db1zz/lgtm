.PHONY: all check test-local

all:
	./run-local-stack.sh

check:
	./run-local-stack.sh --check

test-local:
	bash infra/local-config.test.sh
