/** Normalized seniority tiers matching the backend SeniorityLevel enum. */
export type SeniorityLevel = 'INTERN' | 'JUNIOR' | 'MID' | 'SENIOR' | 'LEAD' | 'UNKNOWN';

/** Per-source or global routing mode (PROXIES auto-falls back to DIRECT when the pool is empty). */
export type ProxyMode = 'DISABLED' | 'DIRECT' | 'PROXIES';

/** Skill extraction engine used by the Redis queue worker. */
export type ExtractorMode = 'REGEX' | 'AI';

/** Top-level dashboard views synced with the URL hash. */
export type PageId = 'overview' | 'graph' | 'jobs' | 'scraper' | 'export';

export const SENIORITY_LEVELS: SeniorityLevel[] = [
  'INTERN',
  'JUNIOR',
  'MID',
  'SENIOR',
  'LEAD',
  'UNKNOWN',
];

/** Canonical list of supported job boards with their API key, UI label, and Neo4j source name. */
export const KNOWN_SOURCES = [
  { key: 'linkedin', label: 'LinkedIn', dbName: 'LinkedIn' },
  { key: 'justjoinit', label: 'JustJoinIT', dbName: 'JustJoinIT' },
  { key: 'nofluffjobs', label: 'NoFluffJobs', dbName: 'NoFluffJobs' },
] as const;

export interface SkillCountView {
  id: string;
  jobCount: number;
}

export interface RelatedSkillView {
  id: string;
  weight: number;
  jobCount: number;
}

export interface SkillGraphEdge {
  source: string;
  target: string;
  weight: number;
}

export interface SkillGraphResponse {
  nodes: SkillCountView[];
  edges: SkillGraphEdge[];
}

export interface GraphStatsResponse {
  totalJobs: number;
  totalSkills: number;
  totalCompanies: number;
  jobsBySource: Record<string, number>;
}

export interface JobSummaryView {
  hashId: string;
  title: string;
  company: string;
  location: string;
  seniority: string;
  source: string;
  url: string;
  postedAt: string | null;
  scrapedAt: string | null;
  skills: string[];
}

export interface SourceRunStats {
  sourceName: string;
  scraped: number;
  queued: number;
  skippedDuplicates: number;
  skippedSeniority: number;
  errors: number;
  blocked: boolean;
  lastError: string | null;
}

export interface ScrapeRunSummary {
  startedAt: string;
  finishedAt: string;
  sources: Record<string, SourceRunStats>;
}

/** Live scraper, queue, proxy pool, and scheduler telemetry from GET /api/scraper/status. */
export interface ScraperStatusResponse {
  running: boolean;
  runningSources: string[];
  extracting: boolean;
  extractionQueueSize: number;
  currentExtractingJob: string | null;
  extractedInSession: number;
  extractionFailuresInSession: number;
  autoScheduleEnabled: boolean;
  nextScheduledScrapeAt: string | null;
  activeProxyMode: ProxyMode;
  availableProxies: number;
  lastProxyRefreshAt: string | null;
  extractorMode: ExtractorMode;
  sourceModes: Record<string, ProxyMode>;
  lastRunSummary: ScrapeRunSummary | null;
}

export interface TriggerResponse {
  started: boolean;
  message: string;
  sources: string[];
}

export interface ProxyRefreshResponse {
  refreshed: boolean;
  aliveProxies: number;
}

export interface DeleteJobsResponse {
  deletedJobs: number;
  removedRedisKeys: number;
  message: string;
}

export interface PurgeRequest {
  source?: string | null;
  includeConfig?: boolean;
  includeProxies?: boolean;
}

export interface PurgeResponse {
  deletedJobs: number;
  clearedDedup: boolean;
  clearedConfig: boolean;
  clearedProxies: boolean;
  source: string | null;
  message: string;
}

/** Mutable scraper and extractor settings persisted in Redis via /api/config. */
export interface RuntimeScraperConfig {
  autoScheduleEnabled: boolean;
  scheduleRateMs: number;
  proxyMode: ProxyMode;
  extractorMode: ExtractorMode;
  allowUnknownSkillTags: boolean;
  aiBaseUrl: string;
  aiModel: string;
  aiApiKey: string;
  aiTimeoutMs: number;
  keywords: string[];
  locations: string[];
  seniorityLevels: SeniorityLevel[];
  maxPages: number;
  hoursOld: number;
  minDelayMs: number;
  maxDelayMs: number;
  pageDelayMs: number;
  connectTimeoutMs: number;
  readTimeoutMs: number;
  maxRetries: number;
  initialBackoffMs: number;
  sourceModes: Record<string, ProxyMode>;
  proxySources: string[];
  regexSkills: Record<string, string[]>;
}
