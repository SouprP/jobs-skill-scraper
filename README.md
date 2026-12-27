# Skill Scraper

A local tool that scrapes IT job postings in Poland and shows which skills companies ask for the most - and which skills show up together.

It pulls public job listings from **LinkedIn**, **JustJoinIT**, and **NoFluffJobs** (no login needed), finds the tech and soft skills mentioned in each posting, saves them into a database, and displays everything in a web dashboard on your computer.

## What It Does

- **Scrapes 3 job boards at the same time** - each site can run directly or through proxies.
- **Finds skills in job descriptions** - matches skills using a customizable word list (default), or optionally asks a local/cloud AI model to read the posting.
- **Shows skill connections** - see the most requested skills, how often skills appear with each other and browse the saved job listings.
- **Exports your data** - download jobs, skills, and skill pairs as CSV or JSON files.
- **Runs locally in Docker** - the database and backend stay private inside Docker; only the web dashboard opens on your machine (`http://localhost:5173`).

## Tech Stack

- **Backend:** Java 25, Spring Boot 4, Maven, Jsoup
- **Frontend:** React 19, TypeScript, Vite, Tailwind CSS, pnpm, Nginx
- **Databases:** Neo4j, Redis
- **Any OpenAI compatible model** (optional)
- **Containers:** Docker

## Prerequisites

**With Docker (recommended):**
- [Docker](https://docs.docker.com/get-docker/)

**Without Docker:**
- [Java 25 (JDK)](https://aws.amazon.com/corretto/) & [Maven 3.9+](https://maven.apache.org/download.cgi)
- [Node.js 22+](https://nodejs.org/) & [pnpm 12](https://pnpm.io/installation)
- [Neo4j](https://neo4j.com/download/)
- [Redis](https://redis.io/downloads/)

## Quick Start

### Docker
```bash
git clone https://github.com/SouprP/jobs-skill-scraper.git
cd jobs-skill-scraper

# without mcp-server
docker compose up -d

# with mcp-server
docker compose --profile mcp up -d
```

Wait a moment for everything to start, then open:

```text
http://localhost:5173
```

### Without Docker

Make sure **Neo4j** and **Redis** are running, then start the backend and frontend in two terminals:
```bash
git clone https://github.com/SouprP/jobs-skill-scraper.git
cd jobs-skill-scraper
```

```bash
# terminal 1: backend (runs on http://localhost:8080)
cd backend
mvn spring-boot:run
```

```bash
# terminal 2: frontend (runs on http://localhost:5173)
cd frontend
pnpm install
pnpm dev
```

```bash
# terminal 3: mcp-server (runs on http://localhost:8090)
cd mcp-server
uv sync
uv run mcp-server
```

## Screenshots

![Overview Dashboard](docs/overview.png)
![Skill Graph](docs/graph.png)
![Job Listings](docs/listings.png)
![Scraper and Settings](docs/config.png)
![Data Export](docs/export.png)
