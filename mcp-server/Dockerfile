# minimal python 3.14 + uv runtime image
FROM ghcr.io/astral-sh/uv:python3.14-bookworm-slim
WORKDIR /app

# install locked dependencies first so source edits reuse the cached venv layer
COPY pyproject.toml uv.lock README.md ./
COPY src ./src
RUN uv sync --frozen --no-dev

# default port (overridden by MCP_PORT in compose.yaml)
ENV MCP_PORT=8090
EXPOSE 8090

CMD ["uv", "run", "--no-sync", "mcp-server"]
