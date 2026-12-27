import os
from typing import Any
from urllib.parse import quote

import httpx
from fastmcp import FastMCP
from starlette.requests import Request
from starlette.responses import JSONResponse

# read server port and internal backend address from docker compose env (with local defaults)
PORT = int(os.environ.get("MCP_PORT", "8090"))
BACKEND_HOST = os.environ.get("BACKEND_HOST", "localhost")
BACKEND_PORT = os.environ.get("BACKEND_PORT", "8080")
BACKEND_URL = f"http://{BACKEND_HOST}:{BACKEND_PORT}"

mcp = FastMCP("Jobs Skill Scraper MCP Server")


def _api_request(
    method: str,
    path: str,
    params: dict[str, Any] | None = None,
    timeout: float = 30.0,
) -> Any:
    """Sends an HTTP request to the private Spring Boot backend and returns parsed JSON."""
    # drop unset optional filters before sending query params
    clean_params = {
        k: v for k, v in (params or {}).items() if v is not None and v != ""
    }
    with httpx.Client(base_url=BACKEND_URL, timeout=timeout) as client:
        response = client.request(method, path, params=clean_params)
        # 409 on /api/scraper/run returns a normal status payload when a scrape is already active
        if response.status_code == 409 and path == "/api/scraper/run":
            return response.json()
        response.raise_for_status()
        return response.json()


@mcp.custom_route("/health", methods=["GET"])
async def health(_request: Request) -> JSONResponse:
    """Lightweight health endpoint used by the Docker Compose healthcheck."""
    return JSONResponse({"status": "ok", "backend": BACKEND_URL})


@mcp.tool
def get_stats(
    seniority: str | None = None,
    source: str | None = None,
    hours_old: int | None = None,
) -> dict[str, Any]:
    """Return total jobs, unique skills, companies, and per-source counts from Neo4j."""
    return _api_request(
        "GET",
        "/api/stats",
        {"seniority": seniority, "source": source, "hoursOld": hours_old},
    )


@mcp.tool
def get_top_skills(
    limit: int = 25,
    seniority: str | None = None,
    source: str | None = None,
    hours_old: int | None = None,
) -> list[dict[str, Any]]:
    """Return the most demanded skills sorted by job count."""
    return _api_request(
        "GET",
        "/api/skills/top",
        {
            "limit": limit,
            "seniority": seniority,
            "source": source,
            "hoursOld": hours_old,
        },
    )


@mcp.tool
def get_related_skills(
    skill_id: str,
    limit: int = 15,
    seniority: str | None = None,
    source: str | None = None,
    hours_old: int | None = None,
) -> list[dict[str, Any]]:
    """Return skills most frequently linked with the given canonical skill ID (e.g. 'java', 'spring_boot')."""
    encoded = quote(skill_id.strip().lower(), safe="")
    return _api_request(
        "GET",
        f"/api/skills/{encoded}/related",
        {
            "limit": limit,
            "seniority": seniority,
            "source": source,
            "hoursOld": hours_old,
        },
    )


@mcp.tool
def get_skill_graph(
    limit: int = 50,
    min_weight: int = 2,
    seniority: str | None = None,
    source: str | None = None,
    hours_old: int | None = None,
) -> dict[str, Any]:
    """Return the skill links graph (nodes and weighted links between skills)."""
    return _api_request(
        "GET",
        "/api/skills/graph",
        {
            "limit": limit,
            "minWeight": min_weight,
            "seniority": seniority,
            "source": source,
            "hoursOld": hours_old,
        },
    )


@mcp.tool
def search_jobs(
    skill: str | None = None,
    seniority: str | None = None,
    source: str | None = None,
    hours_old: int | None = None,
    limit: int = 25,
) -> list[dict[str, Any]]:
    """Search indexed job postings filtered by comma-separated skills, seniority (INTERN/JUNIOR/MID/SENIOR/LEAD), source, or freshness."""
    return _api_request(
        "GET",
        "/api/jobs",
        {
            "skill": skill,
            "seniority": seniority,
            "source": source,
            "hoursOld": hours_old,
            "limit": limit,
        },
    )


@mcp.tool
def get_scraper_status() -> dict[str, Any]:
    """Return live scraper status, active sources, Redis extraction queue size, proxy pool count, and last run summary."""
    return _api_request("GET", "/api/scraper/status")


@mcp.tool
def trigger_scrape(sources: str | None = None) -> dict[str, Any]:
    """Start a background scrape for all enabled sources, or a comma-separated subset (linkedin, justjoinit, nofluffjobs)."""
    return _api_request("POST", "/api/scraper/run", {"sources": sources})


@mcp.tool
def stop_scrape(sources: str | None = None) -> dict[str, Any]:
    """Stop all running scrape workers, or a comma-separated subset (linkedin, justjoinit, nofluffjobs)."""
    return _api_request("POST", "/api/scraper/stop", {"sources": sources})


def run() -> None:
    """Starts the FastMCP Streamable HTTP server on 0.0.0.0:$MCP_PORT."""
    mcp.run(transport="http", host="0.0.0.0", port=PORT)


if __name__ == "__main__":
    run()
