import {
  KNOWN_SOURCES,
  type DeleteJobsResponse,
  type GraphStatsResponse,
  type JobSummaryView,
  type ProxyMode,
  type ProxyRefreshResponse,
  type PurgeRequest,
  type PurgeResponse,
  type RelatedSkillView,
  type RuntimeScraperConfig,
  type ScraperStatusResponse,
  type SkillCountView,
  type SkillGraphResponse,
  type TriggerResponse,
} from './types';

/** HTTP error wrapper preserving the backend status code and parsed message. */
export class ApiError extends Error {
  status: number;

  constructor(status: number, message: string) {
    super(message);
    this.status = status;
  }
}

/** Builds a URL query string while omitting null, undefined, and blank values. */
function buildQuery(params: Record<string, string | number | undefined | null>): string {
  const sp = new URLSearchParams();
  for (const [key, value] of Object.entries(params)) {
    if (value !== undefined && value !== null && String(value).trim() !== '') {
      sp.set(key, String(value));
    }
  }
  const qs = sp.toString();
  return qs ? `?${qs}` : '';
}

/** Executes a JSON request against the local Spring Boot API and throws ApiError on failure. */
async function request<T>(path: string, init?: RequestInit): Promise<T> {
  const res = await fetch(path, {
    ...init,
    headers: {
      Accept: 'application/json',
      ...(init?.body ? { 'Content-Type': 'application/json' } : {}),
      ...init?.headers,
    },
  });

  if (!res.ok) {
    let detail = `${res.status} ${res.statusText}`;
    try {
      const text = await res.text();
      if (text) {
        const parsed = JSON.parse(text) as { message?: string; error?: string };
        detail = parsed.message || parsed.error || text.slice(0, 200);
      }
    } catch {
      // fallback to raw status text when the error body isn't json
    }
    throw new ApiError(res.status, detail);
  }

  return (await res.json()) as T;
}

/** Typed client for all backend REST endpoints proxied under /api. */
export const api = {
  // scraper control & status
  getScraperStatus(): Promise<ScraperStatusResponse> {
    return request<ScraperStatusResponse>('/api/scraper/status');
  },

  /** Triggers a manual scrape; treats HTTP 409 as a normal "already running" response. */
  async triggerScrape(sources?: string[]): Promise<TriggerResponse> {
    const qs = sources && sources.length > 0 ? buildQuery({ sources: sources.join(',') }) : '';
    const res = await fetch(`/api/scraper/run${qs}`, { method: 'POST' });
    const data = (await res.json()) as TriggerResponse;
    // 409 means the selected sources are already running, so return the server message instead of throwing
    if (!res.ok && res.status !== 409) {
      throw new ApiError(res.status, data.message || 'Failed to trigger scrape');
    }
    return data;
  },

  refreshProxies(): Promise<ProxyRefreshResponse> {
    return request<ProxyRefreshResponse>('/api/scraper/proxies/refresh', { method: 'POST' });
  },

  stopScrape(sources?: string[]): Promise<{ stopped: boolean; message: string }> {
    const qs = sources && sources.length > 0 ? buildQuery({ sources: sources.join(',') }) : '';
    return request<{ stopped: boolean; message: string }>(`/api/scraper/stop${qs}`, {
      method: 'POST',
    });
  },

  clearExtractionQueue(): Promise<{ cleared: number; message: string }> {
    return request<{ cleared: number; message: string }>('/api/scraper/queue/clear', {
      method: 'POST',
    });
  },

  // runtime config
  getConfig(): Promise<RuntimeScraperConfig> {
    return request<RuntimeScraperConfig>('/api/config');
  },

  updateConfig(config: RuntimeScraperConfig): Promise<RuntimeScraperConfig> {
    return request<RuntimeScraperConfig>('/api/config', {
      method: 'PUT',
      body: JSON.stringify(config),
    });
  },

  getDefaultRegexSkills(): Promise<Record<string, string[]>> {
    return request<Record<string, string[]>>('/api/config/default-regex-skills');
  },

  // stats, skill graph & jobs
  getStats(params?: {
    seniority?: string;
    source?: string;
    hoursOld?: number;
  }): Promise<GraphStatsResponse> {
    return request<GraphStatsResponse>(`/api/stats${buildQuery(params ?? {})}`);
  },

  getTopSkills(params?: {
    limit?: number;
    seniority?: string;
    source?: string;
    hoursOld?: number;
  }): Promise<SkillCountView[]> {
    return request<SkillCountView[]>(`/api/skills/top${buildQuery(params ?? {})}`);
  },

  getRelatedSkills(
    skillId: string,
    params?: { limit?: number; seniority?: string; source?: string; hoursOld?: number }
  ): Promise<RelatedSkillView[]> {
    return request<RelatedSkillView[]>(
      `/api/skills/${encodeURIComponent(skillId)}/related${buildQuery({
        limit: params?.limit ?? 15,
        seniority: params?.seniority,
        source: params?.source,
        hoursOld: params?.hoursOld,
      })}`
    );
  },

  getSkillGraph(params?: {
    limit?: number;
    minWeight?: number;
    seniority?: string;
    source?: string;
    hoursOld?: number;
    includeEmpty?: boolean;
  }): Promise<SkillGraphResponse> {
    return request<SkillGraphResponse>(
      `/api/skills/graph${buildQuery({
        limit: params?.limit,
        minWeight: params?.minWeight,
        seniority: params?.seniority,
        source: params?.source,
        hoursOld: params?.hoursOld,
        includeEmpty: params?.includeEmpty ? 'true' : undefined,
      })}`
    );
  },

  getJobs(params?: {
    skill?: string;
    seniority?: string;
    source?: string;
    hoursOld?: number;
    limit?: number;
  }): Promise<JobSummaryView[]> {
    return request<JobSummaryView[]>(`/api/jobs${buildQuery(params ?? {})}`);
  },

  deleteJob(hashId: string): Promise<DeleteJobsResponse> {
    return request<DeleteJobsResponse>(`/api/jobs/${encodeURIComponent(hashId)}`, {
      method: 'DELETE',
    });
  },

  deleteJobs(hashIds: string[]): Promise<DeleteJobsResponse> {
    return request<DeleteJobsResponse>('/api/jobs/delete', {
      method: 'POST',
      body: JSON.stringify({ hashIds }),
    });
  },

  purgeDatabases(payload: PurgeRequest = {}): Promise<PurgeResponse> {
    return request<PurgeResponse>('/api/admin/purge', {
      method: 'POST',
      body: JSON.stringify(payload),
    });
  },

  // export download urls
  exportUrls: {
    jobs(params: {
      format: 'csv' | 'json';
      skill?: string;
      seniority?: string;
      source?: string;
      hoursOld?: number;
    }): string {
      return `/api/export/jobs${buildQuery(params)}`;
    },
    skills(params: {
      format: 'csv' | 'json';
      seniority?: string;
      source?: string;
      hoursOld?: number;
    }): string {
      return `/api/export/skills${buildQuery(params)}`;
    },
    cooccurrences(params: {
      format: 'csv' | 'json';
      minWeight?: number;
      seniority?: string;
      source?: string;
      hoursOld?: number;
    }): string {
      return `/api/export/cooccurrences${buildQuery(params)}`;
    },
    snapshot(params: {
      minWeight?: number;
      seniority?: string;
      source?: string;
      hoursOld?: number;
    }): string {
      return `/api/export/snapshot${buildQuery(params)}`;
    },
  },
};

/** Proper-case overrides for canonical skill IDs that simple title-casing would mangle. */
const SKILL_LABEL_OVERRIDES: Record<string, string> = {
  java: 'Java',
  kotlin: 'Kotlin',
  python: 'Python',
  go: 'Go',
  golang: 'Go',
  'c#': 'C#',
  csharp: 'C#',
  'c++': 'C++',
  cpp: 'C++',
  '.net': '.NET',
  dotnet: '.NET',
  typescript: 'TypeScript',
  javascript: 'JavaScript',
  php: 'PHP',
  sql: 'SQL',
  nosql: 'NoSQL',
  'pl/sql': 'PL/SQL',
  't-sql': 'T-SQL',
  mssql: 'MS SQL',
  ms_sql: 'MS SQL',
  spring_boot: 'Spring Boot',
  spring_framework: 'Spring Framework',
  spring_security: 'Spring Security',
  hibernate: 'Hibernate',
  jpa: 'JPA',
  'node.js': 'Node.js',
  nodejs: 'Node.js',
  'next.js': 'Next.js',
  nextjs: 'Next.js',
  'vue.js': 'Vue.js',
  vuejs: 'Vue.js',
  'express.js': 'Express.js',
  nestjs: 'NestJS',
  reactjs: 'React',
  react: 'React',
  angular: 'Angular',
  fastapi: 'FastAPI',
  django: 'Django',
  postgresql: 'PostgreSQL',
  mysql: 'MySQL',
  mariadb: 'MariaDB',
  sqlite: 'SQLite',
  oracle_db: 'Oracle DB',
  mongodb: 'MongoDB',
  redis: 'Redis',
  elasticsearch: 'Elasticsearch',
  opensearch: 'OpenSearch',
  cassandra: 'Cassandra',
  neo4j: 'Neo4j',
  dynamodb: 'DynamoDB',
  kafka: 'Kafka',
  rabbitmq: 'RabbitMQ',
  docker: 'Docker',
  kubernetes: 'Kubernetes',
  aws: 'AWS',
  azure: 'Azure',
  gcp: 'GCP',
  terraform: 'Terraform',
  'ci/cd': 'CI/CD',
  ci_cd: 'CI/CD',
  cicd: 'CI/CD',
  linux: 'Linux',
  'linux/unix': 'Linux / Unix',
  git: 'Git',
  github: 'GitHub',
  gitlab: 'GitLab',
  github_actions: 'GitHub Actions',
  gitlab_ci: 'GitLab CI',
  argocd: 'ArgoCD',
  bitbucket: 'Bitbucket',
  maven: 'Maven',
  gradle: 'Gradle',
  microservices: 'Microservices',
  rest_api: 'REST API',
  rest_apis: 'REST APIs',
  graphql: 'GraphQL',
  grpc: 'gRPC',
  openapi: 'OpenAPI',
  swagger: 'Swagger',
  junit: 'JUnit',
  junit5: 'JUnit 5',
  mockito: 'Mockito',
  prometheus: 'Prometheus',
  grafana: 'Grafana',
  opentelemetry: 'OpenTelemetry',
  devops: 'DevOps',
  devsecops: 'DevSecOps',
  mlops: 'MLOps',
  ios: 'iOS',
  macos: 'macOS',
  soap: 'SOAP',
  soapui: 'SoapUI',
  http: 'HTTP',
  https: 'HTTPS',
  iam: 'IAM',
  rbac: 'RBAC',
  oauth: 'OAuth',
  oauth2: 'OAuth2',
  jwt: 'JWT',
  sso: 'SSO',
  html: 'HTML',
  css: 'CSS',
  scss: 'SCSS',
  tailwindcss: 'Tailwind CSS',
  json: 'JSON',
  xml: 'XML',
  yaml: 'YAML',
  'tcp/ip': 'TCP/IP',
  'ui/ux': 'UI/UX',
  llm: 'LLM',
  ai: 'AI',
  ml: 'ML',
  nlp: 'NLP',
  rag: 'RAG',
  pytorch: 'PyTorch',
  tensorflow: 'TensorFlow',
  numpy: 'NumPy',
  langchain: 'LangChain',
  openai: 'OpenAI',
  power_bi: 'Power BI',
  oop: 'OOP',
  tdd: 'TDD',
  bdd: 'BDD',
  ddd: 'DDD',
  mvc: 'MVC',
  qa: 'QA',
  e2e: 'E2E',
  etl: 'ETL',
  sap: 'SAP',
  crm: 'CRM',
  erp: 'ERP',
};

const UPPERCASE_TOKENS = new Set([
  'api',
  'apis',
  'ai',
  'ml',
  'dl',
  'bi',
  'ci',
  'cd',
  'db',
  'ui',
  'ux',
  'qa',
  'it',
  'ip',
  'os',
  'sql',
  'http',
  'https',
  'rest',
  'soap',
  'rpc',
  'iam',
  'rbac',
  'jwt',
  'sso',
  'ssh',
  'ssl',
  'tls',
  'dns',
  'vpn',
  'tcp',
  'udp',
  'xml',
  'json',
  'yaml',
  'html',
  'css',
  'sdk',
  'cli',
  'ide',
  'jvm',
  'jdk',
  'jpa',
  'orm',
  'oop',
  'tdd',
  'bdd',
  'ddd',
  'mvc',
  'etl',
  'erp',
  'crm',
  'sap',
  'rpa',
  'e2e',
  'aws',
  'gcp',
  'eks',
  'aks',
  'gke',
  'rds',
  'sqs',
  'sns',
  'llm',
  'nlp',
  'rag',
]);

/** Formats a single token (handling slash-separated terms like CI/CD and acronyms). */
function formatWord(word: string): string {
  if (!word) return '';
  if (word.includes('/')) {
    return word
      .split('/')
      .map((seg) => formatWord(seg))
      .join('/');
  }
  const lower = word.toLowerCase();
  if (SKILL_LABEL_OVERRIDES[lower]) return SKILL_LABEL_OVERRIDES[lower];
  if (UPPERCASE_TOKENS.has(lower)) return lower === 'apis' ? 'APIs' : lower.toUpperCase();
  return lower[0].toUpperCase() + lower.slice(1);
}

/** Converts a canonical lowercase skill ID (e.g. "spring_boot") into a readable display label. */
export function formatSkillLabel(id: string): string {
  const key = id.trim().toLowerCase();
  if (!key) return '';
  if (SKILL_LABEL_OVERRIDES[key]) return SKILL_LABEL_OVERRIDES[key];
  return key
    .split(/[_\s]+/)
    .filter(Boolean)
    .map(formatWord)
    .join(' ');
}

/** Returns the compact badge text for a proxy mode (OFF / DIRECT / PROXIES). */
export function formatProxyModeShort(mode: ProxyMode | undefined): string {
  switch (mode) {
    case 'DISABLED':
      return 'OFF';
    case 'PROXIES':
      return 'PROXIES';
    case 'DIRECT':
    default:
      return 'DIRECT';
  }
}

/** Summarizes per-source modes into one short label (DIRECT / PROXIES / OFF / MIXED) plus tooltip detail. */
export function summarizeSourceModes(
  sourceModes?: Record<string, ProxyMode>,
  fallback: ProxyMode = 'DIRECT'
): { label: string; detail: string } {
  const entries = KNOWN_SOURCES.map((src) => ({
    label: src.label,
    mode: sourceModes?.[src.key] ?? fallback,
  }));
  const detail = entries.map((e) => `${e.label}: ${formatProxyModeShort(e.mode)}`).join(' · ');
  const uniqueModes = new Set(entries.map((e) => e.mode));
  if (uniqueModes.size === 1) {
    return { label: formatProxyModeShort(entries[0].mode), detail };
  }
  const activeModes = entries.filter((e) => e.mode !== 'DISABLED');
  if (activeModes.length === 0) {
    return { label: 'OFF', detail };
  }
  return { label: 'MIXED', detail };
}

/** Formats an ISO timestamp into a compact relative string (e.g. "5m ago", "3d ago"). */
export function formatRelativeTime(iso: string | null): string {
  if (!iso) return '—';
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return '—';
  const diffSec = Math.floor((Date.now() - date.getTime()) / 1000);
  if (diffSec < 0) return date.toLocaleDateString();
  if (diffSec < 60) return `${diffSec}s ago`;
  const diffMin = Math.floor(diffSec / 60);
  if (diffMin < 60) return `${diffMin}m ago`;
  const diffHr = Math.floor(diffMin / 60);
  if (diffHr < 48) return `${diffHr}h ago`;
  const diffDays = Math.floor(diffHr / 24);
  if (diffDays < 30) return `${diffDays}d ago`;
  return date.toLocaleDateString();
}

/** Formats the remaining time until a future ISO timestamp (e.g. next scheduled scrape). */
export function formatCountdown(targetIso: string | null, nowMs: number): string {
  if (!targetIso) return 'Paused';
  const target = new Date(targetIso).getTime();
  if (Number.isNaN(target)) return 'Paused';
  const remainingSec = Math.max(0, Math.floor((target - nowMs) / 1000));
  if (remainingSec <= 0) return 'Due now';
  const days = Math.floor(remainingSec / 86_400);
  const hours = Math.floor((remainingSec % 86_400) / 3_600);
  const minutes = Math.floor((remainingSec % 3_600) / 60);
  const seconds = remainingSec % 60;
  if (days > 0) return `${days}d ${hours}h ${minutes}m`;
  if (hours > 0) return `${hours}h ${minutes}m ${seconds}s`;
  if (minutes > 0) return `${minutes}m ${seconds}s`;
  return `${seconds}s`;
}
