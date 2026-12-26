FROM emscripten/emsdk:7.0.5

ENV EM_CACHE=/opt/compiler-cache
RUN mkdir -p "$EM_CACHE" \
    && printf '#include <iostream>\nint main() { std::cout << 1; }' \
       | /emsdk/upstream/emscripten/em++ -O2 -sSTANDALONE_WASM=1 -sALLOW_MEMORY_GROWTH=1 -x c++ -o /tmp/warmup.wasm - \
    && rm /tmp/warmup.wasm

COPY compiler-worker.py /opt/compiler-worker.py
ENTRYPOINT ["python3", "/opt/compiler-worker.py"]
