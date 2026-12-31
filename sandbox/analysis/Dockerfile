FROM python:3.14-slim-bookworm
# 仅构建阶段获取依赖。运行阶段无安装器，工作负载仍须由 OpenSandbox 强制隔离。
RUN apt-get update && apt-get install -y --no-install-recommends fonts-noto-cjk libseccomp2 \
    && rm -rf /var/lib/apt/lists/*
RUN python -m pip install --no-cache-dir --only-binary=:all: \
    pandas numpy matplotlib openpyxl python-docx pypdf reportlab Pillow defusedxml \
    && python -m pip uninstall -y pip
ENV MPLBACKEND=Agg OPENBLAS_NUM_THREADS=1 PIP_NO_INDEX=1
COPY runner.py validate.py /opt/analysis/
RUN chmod 0555 /opt/analysis/*.py && mkdir /tmp/input /tmp/output && chown 65534:65534 /tmp/output
CMD ["sleep", "infinity"]
