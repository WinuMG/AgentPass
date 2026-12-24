# MediBot's web chat and its AI agent. Stage 1 installs exactly what uv.lock says, stage 2 holds only Python, that and the code.
FROM ghcr.io/astral-sh/uv:python3.12-bookworm-slim AS build
ENV UV_COMPILE_BYTECODE=1 UV_LINK_MODE=copy UV_PYTHON_DOWNLOADS=0
WORKDIR /app
COPY pyproject.toml uv.lock ./
RUN uv sync --locked --no-dev --no-install-project
COPY . .

FROM python:3.12-slim
# Base images are rebuilt only now and then. This adds the security updates that exist on the day of the build.
RUN apt-get update -qq && apt-get upgrade -y -qq && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=build /app /app
ENV PATH=/app/.venv/bin:$PATH PYTHONUNBUFFERED=1
RUN useradd --system --uid 10001 medibot
USER 10001
EXPOSE 3001
CMD ["python", "medibot.py"]
