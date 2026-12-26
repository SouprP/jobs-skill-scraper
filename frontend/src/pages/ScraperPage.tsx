import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  ArrowDown,
  ArrowUp,
  Play,
  RefreshCw,
  RotateCcw,
  Save,
  Server,
  Square,
  XCircle,
} from 'lucide-react';
import { api, formatProxyModeShort, formatRelativeTime } from '../api/client';
import {
  KNOWN_SOURCES,
  SENIORITY_LEVELS,
  type ExtractorMode,
  type ProxyMode,
  type RuntimeScraperConfig,
  type ScraperStatusResponse,
  type SeniorityLevel,
} from '../api/types';
import { DatabaseMaintenancePanel } from '../components/DatabaseMaintenancePanel';
import { FeedbackBanner, type FeedbackMessage } from '../components/FeedbackBanner';
import { Panel } from '../components/Panel';
import { RegexRulesEditor } from '../components/RegexRulesEditor';

interface ScraperPageProps {
  status: ScraperStatusResponse | null;
  onRefreshStatus: () => void;
}

type RunSortKey = 'source' | 'scraped' | 'queued' | 'duplicates' | 'seniority';

const AI_PRESETS = [
  {
    label: 'Docker Model Runner',
    baseUrl: 'http://localhost:12434/engines/llama.cpp/v1',
    model: 'docker.io/ai/qwen2.5:7B-Q4_0',
    timeoutMs: 45000,
  },
  {
    label: 'Ollama',
    baseUrl: 'http://localhost:11434/v1',
    model: 'qwen2.5:7b',
    timeoutMs: 45000,
  },
  {
    label: 'OpenAI',
    baseUrl: 'https://api.openai.com/v1',
    model: 'gpt-4o-mini',
    timeoutMs: 25000,
  },
  {
    label: 'Gemini',
    baseUrl: 'https://generativelanguage.googleapis.com/v1beta/openai',
    model: 'gemini-2.5-flash',
    timeoutMs: 25000,
  },
  {
    label: 'Claude',
    baseUrl: 'https://api.anthropic.com/v1',
    model: 'claude-3-5-haiku-latest',
    timeoutMs: 25000,
  },
  {
    label: 'OpenRouter',
    baseUrl: 'https://openrouter.ai/api/v1',
    model: 'openai/gpt-4o-mini',
    timeoutMs: 30000,
  },
];

/** Splits a newline-delimited textarea into trimmed, non-empty strings. */
function parseLineList(text: string): string[] {
  return text
    .split(/\r?\n/)
    .map((s) => s.trim())
    .filter(Boolean);
}

/** Converts the editable comma-separated regex draft map back into the API payload format. */
function buildRegexPayload(drafts: Record<string, string>): Record<string, string[]> {
  const result: Record<string, string[]> = {};
  for (const [key, rawTerms] of Object.entries(drafts)) {
    const cleanTerms = rawTerms
      .split(',')
      .map((t) => t.trim())
      .filter(Boolean);
    if (key.trim() && cleanTerms.length > 0) {
      result[key.trim()] = cleanTerms;
    }
  }
  return result;
}

/**
 * Scraper control center: per-source worker controls, Redis extraction queue banner,
 * live runtime configuration form, AI provider presets, regex catalog editor, and DB purge panel.
 */
export function ScraperPage({ status, onRefreshStatus }: ScraperPageProps) {
  const [config, setConfig] = useState<RuntimeScraperConfig | null>(null);
  const [keywordsText, setKeywordsText] = useState('');
  const [locationsText, setLocationsText] = useState('');
  const [proxySourcesText, setProxySourcesText] = useState('');
  const [regexDrafts, setRegexDrafts] = useState<Record<string, string>>({});
  const [savedSnapshot, setSavedSnapshot] = useState<string>('');
  const [runSortKey, setRunSortKey] = useState<RunSortKey>('source');
  const [runSortDir, setRunSortDir] = useState<'asc' | 'desc'>('asc');

  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const [refreshingProxies, setRefreshingProxies] = useState(false);
  const [clearingQueue, setClearingQueue] = useState(false);
  const [purging, setPurging] = useState(false);
  const [feedback, setFeedback] = useState<FeedbackMessage | null>(null);

  /** Hydrates form state and captures a serialized baseline snapshot for dirty-state detection. */
  const hydrateForm = useCallback((cfg: RuntimeScraperConfig) => {
    const kwText = (cfg.keywords ?? []).join('\n');
    const locText = (cfg.locations ?? []).join('\n');
    const proxyText = (cfg.proxySources ?? []).join('\n');
    const drafts: Record<string, string> = {};
    for (const [k, terms] of Object.entries(cfg.regexSkills ?? {})) {
      drafts[k] = (terms ?? []).join(', ');
    }
    setConfig(cfg);
    setKeywordsText(kwText);
    setLocationsText(locText);
    setProxySourcesText(proxyText);
    setRegexDrafts(drafts);
    setSavedSnapshot(
      JSON.stringify({
        ...cfg,
        keywords: parseLineList(kwText),
        locations: parseLineList(locText),
        proxySources: parseLineList(proxyText),
        regexSkills: buildRegexPayload(drafts),
      })
    );
  }, []);

  const loadConfig = useCallback(async () => {
    setLoading(true);
    try {
      const cfg = await api.getConfig();
      hydrateForm(cfg);
    } catch (err) {
      setFeedback({
        type: 'err',
        text: err instanceof Error ? err.message : 'Failed to load runtime config',
      });
    } finally {
      setLoading(false);
    }
  }, [hydrateForm]);

  useEffect(() => {
    void loadConfig();
  }, [loadConfig]);

  const currentPayload = useMemo<RuntimeScraperConfig | null>(() => {
    if (!config) return null;
    return {
      ...config,
      keywords: parseLineList(keywordsText),
      locations: parseLineList(locationsText),
      proxySources: parseLineList(proxySourcesText),
      regexSkills: buildRegexPayload(regexDrafts),
    };
  }, [config, keywordsText, locationsText, proxySourcesText, regexDrafts]);

  const isDirty = useMemo(() => {
    if (!currentPayload || !savedSnapshot) return false;
    return JSON.stringify(currentPayload) !== savedSnapshot;
  }, [currentPayload, savedSnapshot]);

  const handleTriggerScrape = async (sources?: string[]) => {
    setFeedback(null);
    try {
      const res = await api.triggerScrape(sources);
      const dirtyNote =
        res.started && isDirty
          ? ' (Note: unsaved config edits below are not applied until you click Save Config.)'
          : '';
      setFeedback({ type: res.started ? 'ok' : 'err', text: `${res.message}${dirtyNote}` });
      onRefreshStatus();
    } catch (err) {
      setFeedback({
        type: 'err',
        text: err instanceof Error ? err.message : 'Failed to trigger scrape',
      });
    }
  };

  const handleStopScrape = async (sources?: string[]) => {
    setFeedback(null);
    try {
      const res = await api.stopScrape(sources);
      setFeedback({ type: res.stopped ? 'ok' : 'err', text: res.message });
      onRefreshStatus();
    } catch (err) {
      setFeedback({
        type: 'err',
        text: err instanceof Error ? err.message : 'Failed to stop scrape',
      });
    }
  };

  const handleClearQueue = async () => {
    setClearingQueue(true);
    setFeedback(null);
    try {
      const res = await api.clearExtractionQueue();
      setFeedback({ type: 'ok', text: res.message });
      onRefreshStatus();
    } catch (err) {
      setFeedback({
        type: 'err',
        text: err instanceof Error ? err.message : 'Failed to clear extraction queue',
      });
    } finally {
      setClearingQueue(false);
    }
  };

  const handleRefreshProxies = async () => {
    setRefreshingProxies(true);
    setFeedback(null);
    try {
      const res = await api.refreshProxies();
      setFeedback({
        type: 'ok',
        text: `Proxy pool refreshed: ${res.aliveProxies} alive proxies in Redis.`,
      });
      onRefreshStatus();
    } catch (err) {
      setFeedback({
        type: 'err',
        text: err instanceof Error ? err.message : 'Proxy refresh failed',
      });
    } finally {
      setRefreshingProxies(false);
    }
  };

  const handleSaveConfig = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!currentPayload) return;
    setSaving(true);
    setFeedback(null);
    try {
      const saved = await api.updateConfig(currentPayload);
      hydrateForm(saved);
      onRefreshStatus();
      setFeedback({ type: 'ok', text: 'Runtime configuration saved to Redis.' });
    } catch (err) {
      setFeedback({
        type: 'err',
        text: err instanceof Error ? err.message : 'Failed to save configuration',
      });
    } finally {
      setSaving(false);
    }
  };

  const toggleSeniority = (lvl: SeniorityLevel) => {
    if (!config) return;
    const set = new Set(config.seniorityLevels ?? []);
    if (set.has(lvl)) set.delete(lvl);
    else set.add(lvl);
    setConfig({ ...config, seniorityLevels: Array.from(set) });
  };

  /** Sets every job board to the same routing mode via the global dropdown. */
  const handleGlobalModeChange = (mode: ProxyMode) => {
    if (!config) return;
    const nextModes: Record<string, ProxyMode> = { ...(config.sourceModes ?? {}) };
    for (const src of KNOWN_SOURCES) {
      nextModes[src.key] = mode;
    }
    setConfig({ ...config, proxyMode: mode, sourceModes: nextModes });
  };

  /** Updates one site's routing mode and keeps the fallback global proxyMode coherent. */
  const handleSiteModeChange = (sourceKey: string, mode: ProxyMode) => {
    if (!config) return;
    const nextModes: Record<string, ProxyMode> = {
      ...(config.sourceModes ?? {}),
      [sourceKey]: mode,
    };
    const allModes = KNOWN_SOURCES.map((s) => nextModes[s.key] ?? config.proxyMode ?? 'DIRECT');
    const unique = new Set(allModes);
    // collapse back to a single global mode when every site matches again
    const nextGlobal =
      unique.size === 1
        ? allModes[0]
        : config.proxyMode === 'DISABLED' && mode !== 'DISABLED'
        ? mode
        : config.proxyMode;
    setConfig({ ...config, proxyMode: nextGlobal, sourceModes: nextModes });
  };

  const handleResetDefaultRegexSkills = async () => {
    try {
      const defaults = await api.getDefaultRegexSkills();
      const drafts: Record<string, string> = {};
      for (const [k, terms] of Object.entries(defaults)) {
        drafts[k] = terms.join(', ');
      }
      setRegexDrafts(drafts);
      setFeedback({
        type: 'info',
        text: `Loaded ${Object.keys(drafts).length} default regex skill rules (click Save Config to persist).`,
      });
    } catch (err) {
      setFeedback({
        type: 'err',
        text: err instanceof Error ? err.message : 'Failed to load default regex skills',
      });
    }
  };

  const handlePurge = async (options: {
    source: string | null;
    includeConfig: boolean;
    includeProxies: boolean;
  }) => {
    setPurging(true);
    setFeedback(null);
    try {
      const res = await api.purgeDatabases(options);
      setFeedback({ type: 'ok', text: res.message });
      onRefreshStatus();
      if (options.source === null && options.includeConfig) {
        await loadConfig();
      }
    } catch (err) {
      setFeedback({
        type: 'err',
        text: err instanceof Error ? err.message : 'Database purge failed',
      });
    } finally {
      setPurging(false);
    }
  };

  const queueActive = Boolean(status?.extracting || (status?.extractionQueueSize ?? 0) > 0);
  const allStatusSourcesDisabled = status
    ? KNOWN_SOURCES.every(
        (s) => (status.sourceModes?.[s.key] ?? status.activeProxyMode) === 'DISABLED'
      )
    : false;
  const globalModeValue = useMemo<ProxyMode | '__CUSTOM__'>(() => {
    if (!config) return 'DIRECT';
    const modes = KNOWN_SOURCES.map((s) => config.sourceModes?.[s.key] ?? config.proxyMode ?? 'DIRECT');
    const unique = new Set(modes);
    return unique.size === 1 ? modes[0] : '__CUSTOM__';
  }, [config]);
  const purgeDisabledReason = status?.running
    ? 'Disabled while scraping is active'
    : status?.extracting
    ? 'Disabled while extraction queue is processing'
    : undefined;

  const toggleRunSort = (key: RunSortKey) => {
    if (runSortKey === key) {
      setRunSortDir((d) => (d === 'asc' ? 'desc' : 'asc'));
    } else {
      setRunSortKey(key);
      setRunSortDir(key === 'source' ? 'asc' : 'desc');
    }
  };

  const sortedRunSources = useMemo(() => {
    if (!status?.lastRunSummary) return [];
    const entries = Object.entries(status.lastRunSummary.sources);
    entries.sort(([, a], [, b]) => {
      let cmp = 0;
      if (runSortKey === 'source') cmp = a.sourceName.localeCompare(b.sourceName);
      else if (runSortKey === 'scraped') cmp = a.scraped - b.scraped;
      else if (runSortKey === 'queued') cmp = a.queued - b.queued;
      else if (runSortKey === 'duplicates') cmp = a.skippedDuplicates - b.skippedDuplicates;
      else cmp = a.skippedSeniority - b.skippedSeniority;
      return runSortDir === 'asc' ? cmp : -cmp;
    });
    return entries;
  }, [status?.lastRunSummary, runSortKey, runSortDir]);

  const renderRunSortIcon = (key: RunSortKey) => {
    if (runSortKey !== key) return null;
    return runSortDir === 'asc' ? (
      <ArrowUp className="w-3 h-3 inline ml-0.5 text-[#1D4ED8]" />
    ) : (
      <ArrowDown className="w-3 h-3 inline ml-0.5 text-[#1D4ED8]" />
    );
  };

  return (
    <div className="space-y-2.5">
      {/* header bar */}
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex items-baseline gap-2.5">
          <h2 className="text-base font-bold text-[#1F2937]">Scraper &amp; Runtime Config</h2>
          <span className="text-xs text-[#6B7280]">
            Independent per-source workers &amp; Redis-persisted settings
          </span>
        </div>
        <div className="flex flex-wrap items-center gap-1.5">
          <button
            type="button"
            onClick={() => void handleRefreshProxies()}
            disabled={refreshingProxies}
            className="btn-secondary"
          >
            <Server className={`w-3.5 h-3.5 ${refreshingProxies ? 'animate-pulse' : ''}`} />
            {refreshingProxies
              ? 'Validating...'
              : `Refresh Proxies (${status?.availableProxies ?? 0})`}
          </button>
          {status?.running ? (
            <button type="button" onClick={() => void handleStopScrape()} className="btn-danger">
              <Square className="w-3 h-3 fill-current" />
              Stop Scrape
            </button>
          ) : (
            <button
              type="button"
              onClick={() => void handleTriggerScrape()}
              disabled={allStatusSourcesDisabled}
              title={
                allStatusSourcesDisabled
                  ? 'All sources are currently DISABLED in saved config'
                  : undefined
              }
              className="btn-primary"
            >
              <Play className="w-3 h-3" />
              Trigger Scrape
            </button>
          )}
        </div>
      </div>

      <FeedbackBanner feedback={feedback} onDismiss={() => setFeedback(null)} />

      {/* execution & live workers panel */}
      <Panel
        title="Scrape Execution & Workers"
        meta={
          status?.lastProxyRefreshAt ? (
            <span>Proxies updated {formatRelativeTime(status.lastProxyRefreshAt)}</span>
          ) : undefined
        }
        collapsible
      >
        <div className="space-y-2.5">
          {/* independent worker pills */}
          <div className="flex flex-wrap items-center gap-1.5">
            <span className="text-[11px] text-[#6B7280] mr-1">Workers:</span>
            {KNOWN_SOURCES.map((src) => {
              const siteMode =
                status?.sourceModes?.[src.key] ?? status?.activeProxyMode ?? 'DIRECT';
              const enabled = siteMode !== 'DISABLED';
              const isSourceRunning = status?.runningSources?.includes(src.key) ?? false;
              return (
                <div
                  key={src.key}
                  className={`inline-flex items-center gap-1.5 px-2 py-0.5 rounded text-xs border ${
                    isSourceRunning
                      ? 'bg-[#EFF6FF] border-[#93C5FD] text-[#1D4ED8]'
                      : enabled
                      ? 'bg-[#F9FAFB] border-[#D1D5DB] text-[#1F2937]'
                      : 'bg-[#F3F4F6] border-[#E5E7EB] text-[#6B7280]'
                  }`}
                >
                  <span
                    className={`w-1.5 h-1.5 rounded-full ${
                      isSourceRunning
                        ? 'bg-[#3B82F6] animate-pulse'
                        : enabled
                        ? 'bg-[#10B981]'
                        : 'bg-[#9CA3AF]'
                    }`}
                  />
                  <span className={!enabled && !isSourceRunning ? 'line-through' : 'font-medium'}>
                    {src.label}
                  </span>
                  <span className="font-mono text-[10px] px-1 rounded bg-white border border-[#E5E7EB] text-[#4B5563]">
                    {formatProxyModeShort(siteMode)}
                  </span>
                  {isSourceRunning ? (
                    <button
                      type="button"
                      onClick={() => void handleStopScrape([src.key])}
                      aria-label={`Stop ${src.label}`}
                      title={`Stop ${src.label}`}
                      className="p-0.5 text-[#DC2626] hover:bg-[#FEF2F2] rounded cursor-pointer"
                    >
                      <Square className="w-3 h-3 fill-current" />
                    </button>
                  ) : (
                    <button
                      type="button"
                      onClick={() => void handleTriggerScrape([src.key])}
                      disabled={!enabled}
                      aria-label={`Run ${src.label}`}
                      title={
                        enabled
                          ? `Run ${src.label} (${formatProxyModeShort(siteMode)})`
                          : `${src.label} is DISABLED`
                      }
                      className="p-0.5 text-[#1D4ED8] hover:bg-[#EFF6FF] rounded cursor-pointer disabled:opacity-35 disabled:cursor-not-allowed"
                    >
                      <Play className="w-3 h-3" />
                    </button>
                  )}
                </div>
              );
            })}
          </div>

          {/* active extraction queue strip */}
          {queueActive && (
            <div className="rounded bg-[#EFF6FF] border border-[#BFDBFE] px-2.5 py-1.5 flex flex-wrap items-center justify-between gap-2 text-xs">
              <div className="flex flex-wrap items-center gap-2 min-w-0">
                <span className="w-2 h-2 rounded-full bg-[#3B82F6] animate-pulse shrink-0" />
                <span className="font-semibold text-[#1D4ED8]">
                  Queue ({status?.extractorMode ?? 'REGEX'})
                </span>
                <span className="font-mono text-[#1F2937]">
                  {status?.extractionQueueSize ?? 0} pending · {status?.extractedInSession ?? 0}{' '}
                  done
                  {(status?.extractionFailuresInSession ?? 0) > 0 && (
                    <span className="delta-down">
                      {' '}
                      · {status?.extractionFailuresInSession} failed
                    </span>
                  )}
                </span>
                {status?.currentExtractingJob && (
                  <span
                    className="text-[11px] text-[#4B5563] font-mono truncate max-w-md"
                    title={status.currentExtractingJob}
                  >
                    — {status.currentExtractingJob}
                  </span>
                )}
              </div>
              <button
                type="button"
                onClick={() => void handleClearQueue()}
                disabled={clearingQueue}
                className="btn-danger py-0.5 px-2 text-[11px]"
              >
                <XCircle className="w-3 h-3" />
                {clearingQueue ? 'Clearing...' : 'Stop & Clear Queue'}
              </button>
            </div>
          )}

          {/* sortable last run table */}
          {sortedRunSources.length > 0 && (
            <div className="border border-[#E5E7EB] rounded overflow-x-auto">
              <table className="table">
                <thead>
                  <tr>
                    <th
                      aria-sort={
                        runSortKey === 'source'
                          ? runSortDir === 'asc'
                            ? 'ascending'
                            : 'descending'
                          : 'none'
                      }
                    >
                      <button
                        type="button"
                        onClick={() => toggleRunSort('source')}
                        className="inline-flex items-center hover:text-[#1F2937] cursor-pointer"
                      >
                        Source {renderRunSortIcon('source')}
                      </button>
                    </th>
                    <th
                      aria-sort={
                        runSortKey === 'scraped'
                          ? runSortDir === 'asc'
                            ? 'ascending'
                            : 'descending'
                          : 'none'
                      }
                    >
                      <button
                        type="button"
                        onClick={() => toggleRunSort('scraped')}
                        className="inline-flex items-center hover:text-[#1F2937] cursor-pointer ml-auto"
                      >
                        Scraped {renderRunSortIcon('scraped')}
                      </button>
                    </th>
                    <th
                      aria-sort={
                        runSortKey === 'queued'
                          ? runSortDir === 'asc'
                            ? 'ascending'
                            : 'descending'
                          : 'none'
                      }
                    >
                      <button
                        type="button"
                        onClick={() => toggleRunSort('queued')}
                        className="inline-flex items-center hover:text-[#1F2937] cursor-pointer ml-auto"
                      >
                        Queued {renderRunSortIcon('queued')}
                      </button>
                    </th>
                    <th
                      aria-sort={
                        runSortKey === 'duplicates'
                          ? runSortDir === 'asc'
                            ? 'ascending'
                            : 'descending'
                          : 'none'
                      }
                    >
                      <button
                        type="button"
                        onClick={() => toggleRunSort('duplicates')}
                        className="inline-flex items-center hover:text-[#1F2937] cursor-pointer ml-auto"
                      >
                        Duplicates {renderRunSortIcon('duplicates')}
                      </button>
                    </th>
                    <th
                      aria-sort={
                        runSortKey === 'seniority'
                          ? runSortDir === 'asc'
                            ? 'ascending'
                            : 'descending'
                          : 'none'
                      }
                    >
                      <button
                        type="button"
                        onClick={() => toggleRunSort('seniority')}
                        className="inline-flex items-center hover:text-[#1F2937] cursor-pointer ml-auto"
                      >
                        Filtered {renderRunSortIcon('seniority')}
                      </button>
                    </th>
                    <th>Status</th>
                    <th className="text-left">Last Error</th>
                  </tr>
                </thead>
                <tbody>
                  {sortedRunSources.map(([key, s]) => (
                    <tr key={key}>
                      <td className="font-medium text-[#1F2937]">{s.sourceName}</td>
                      <td className="font-mono">{s.scraped}</td>
                      <td className="font-mono delta-up font-medium">{s.queued}</td>
                      <td className="font-mono text-[#6B7280]">{s.skippedDuplicates}</td>
                      <td className="font-mono text-[#6B7280]">{s.skippedSeniority}</td>
                      <td>
                        <span
                          className={`font-semibold ${
                            s.blocked
                              ? 'value-warn'
                              : s.errors > 0
                              ? 'delta-down'
                              : 'delta-up'
                          }`}
                        >
                          {s.blocked ? 'Blocked' : s.errors > 0 ? `${s.errors} err` : 'OK'}
                        </span>
                      </td>
                      <td
                        className="text-left text-[#6B7280] max-w-xs truncate"
                        title={s.lastError ?? undefined}
                      >
                        {s.lastError ?? '—'}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </div>
      </Panel>

      {/* runtime configuration form */}
      {loading || !config ? (
        <div className="card py-8 text-center text-xs text-[#6B7280]">
          Loading configuration...
        </div>
      ) : (
        <form onSubmit={(e) => void handleSaveConfig(e)} className="space-y-2.5">
          <Panel
            title="Runtime Settings"
            meta={
              isDirty ? (
                <span className="value-warn font-semibold">Unsaved changes</span>
              ) : (
                <span>Synced with Redis</span>
              )
            }
            actions={
              <div className="flex items-center gap-1.5">
                <button
                  type="button"
                  onClick={() => void loadConfig()}
                  className="btn-secondary py-0.5 px-2 text-[11px]"
                >
                  <RotateCcw className="w-3 h-3" />
                  Reload
                </button>
                <button
                  type="submit"
                  disabled={saving}
                  className="btn-success py-0.5 px-2.5 text-[11px]"
                >
                  {saving ? (
                    <RefreshCw className="w-3 h-3 animate-spin" />
                  ) : (
                    <Save className="w-3 h-3" />
                  )}
                  Save Config
                </button>
              </div>
            }
            collapsible
          >
            <div className="space-y-3">
              {/* row 1: global source mode, extractor, scheduler */}
              <div className="grid grid-cols-1 md:grid-cols-3 gap-2.5">
                <label className="space-y-1 block">
                  <span className="card-label block">Global Source Mode (sets all sites)</span>
                  <select
                    className="input-dense w-full"
                    value={globalModeValue}
                    onChange={(e) => {
                      const val = e.target.value;
                      if (val !== '__CUSTOM__') {
                        handleGlobalModeChange(val as ProxyMode);
                      }
                    }}
                  >
                    {globalModeValue === '__CUSTOM__' && (
                      <option value="__CUSTOM__" disabled>
                        CUSTOM (Per-site modes below)
                      </option>
                    )}
                    <option value="DIRECT">DIRECT (No proxy)</option>
                    <option value="PROXIES">PROXIES (Proxy pool, auto-fallback to direct)</option>
                    <option value="DISABLED">DISABLED (All sources off)</option>
                  </select>
                </label>

                <label className="space-y-1 block">
                  <span className="card-label block">Skill Extractor Mode</span>
                  <select
                    className="input-dense w-full"
                    value={config.extractorMode}
                    onChange={(e) =>
                      setConfig({ ...config, extractorMode: e.target.value as ExtractorMode })
                    }
                  >
                    <option value="REGEX">REGEX (Fast deterministic catalog)</option>
                    <option value="AI">AI (Local Docker LLM / Cloud API + REGEX fallback)</option>
                  </select>
                </label>

                <div className="space-y-1">
                  <span className="card-label block">Scheduler</span>
                  <div className="flex items-center gap-1.5">
                    <label className="flex-1 flex items-center gap-2 input-dense cursor-pointer">
                      <input
                        type="checkbox"
                        checked={config.autoScheduleEnabled}
                        onChange={(e) =>
                          setConfig({ ...config, autoScheduleEnabled: e.target.checked })
                        }
                        className="accent-[#3B82F6]"
                      />
                      <span>Auto-scrape</span>
                    </label>
                    <label
                      className="flex items-center gap-1 input-dense"
                      title="Interval between scheduled scrapes in minutes"
                    >
                      <span className="text-[#6B7280]">Every</span>
                      <input
                        type="number"
                        min={1}
                        max={10080}
                        className="w-14 bg-transparent text-right font-mono text-[#1F2937] focus:outline-none"
                        value={Math.max(
                          1,
                          Math.round((config.scheduleRateMs ?? 14_400_000) / 60_000)
                        )}
                        onChange={(e) =>
                          setConfig({
                            ...config,
                            scheduleRateMs: Math.max(1, Number(e.target.value) || 60) * 60_000,
                          })
                        }
                      />
                      <span className="text-[#6B7280]">min</span>
                    </label>
                  </div>
                </div>
              </div>

              {/* row 2: per-site mode & seniorities */}
              <div className="grid grid-cols-1 md:grid-cols-2 gap-2.5">
                <div className="space-y-1">
                  <span className="card-label block">Per-Site Mode</span>
                  <div className="flex flex-wrap gap-1.5">
                    {KNOWN_SOURCES.map((src) => {
                      const mode = config.sourceModes?.[src.key] ?? config.proxyMode ?? 'DIRECT';
                      const pillStyle =
                        mode === 'DISABLED'
                          ? 'bg-[#F3F4F6] border-[#E5E7EB] text-[#6B7280]'
                          : mode === 'DIRECT'
                          ? 'bg-[#ECFDF5] border-[#A7F3D0] text-[#065F46]'
                          : 'bg-[#EFF6FF] border-[#BFDBFE] text-[#1E40AF]';
                      return (
                        <div
                          key={src.key}
                          className={`inline-flex items-center gap-1.5 pl-2.5 pr-1 py-0.5 rounded text-xs border ${pillStyle}`}
                        >
                          <span className={mode === 'DISABLED' ? 'line-through' : 'font-semibold'}>
                            {src.label}
                          </span>
                          <select
                            aria-label={`${src.label} mode`}
                            value={mode}
                            onChange={(e) =>
                              handleSiteModeChange(src.key, e.target.value as ProxyMode)
                            }
                            className="bg-white border border-[#D1D5DB] rounded px-1 py-0.2 text-[11px] font-mono text-[#1F2937] cursor-pointer"
                          >
                            <option value="DIRECT">DIRECT</option>
                            <option value="PROXIES">PROXIES</option>
                            <option value="DISABLED">DISABLED</option>
                          </select>
                        </div>
                      );
                    })}
                  </div>
                </div>

                <div className="space-y-1">
                  <span className="card-label block">Target Seniority Levels</span>
                  <div className="flex flex-wrap gap-1.5">
                    {SENIORITY_LEVELS.filter((s) => s !== 'UNKNOWN').map((lvl) => {
                      const checked = config.seniorityLevels?.includes(lvl) ?? false;
                      return (
                        <label
                          key={lvl}
                          className={`inline-flex items-center gap-1.5 px-2 py-1 rounded text-xs border cursor-pointer ${
                            checked
                              ? 'bg-[#EFF6FF] border-[#93C5FD] text-[#1D4ED8] font-medium'
                              : 'bg-white border-[#D1D5DB] text-[#4B5563]'
                          }`}
                        >
                          <input
                            type="checkbox"
                            checked={checked}
                            onChange={() => toggleSeniority(lvl)}
                            className="accent-[#3B82F6]"
                          />
                          <span>{lvl}</span>
                        </label>
                      );
                    })}
                  </div>
                </div>
              </div>

              {/* row 3: keywords & locations */}
              <div className="grid grid-cols-1 md:grid-cols-2 gap-2.5">
                <label className="space-y-1 block">
                  <span className="card-label block">Keywords (one per line)</span>
                  <textarea
                    rows={4}
                    className="input-dense w-full font-mono"
                    value={keywordsText}
                    onChange={(e) => setKeywordsText(e.target.value)}
                  />
                </label>

                <label className="space-y-1 block">
                  <span className="card-label block">Locations (one per line)</span>
                  <textarea
                    rows={4}
                    className="input-dense w-full font-mono"
                    value={locationsText}
                    onChange={(e) => setLocationsText(e.target.value)}
                  />
                </label>
              </div>

              {/* row 4: pagination, freshness & rate limiting */}
              <div className="grid grid-cols-2 sm:grid-cols-3 lg:grid-cols-6 gap-2">
                <label className="space-y-0.5 block">
                  <span className="card-label block">Max Pages</span>
                  <input
                    type="number"
                    min={1}
                    max={20}
                    className="input-dense w-full font-mono text-right"
                    value={config.maxPages}
                    onChange={(e) => setConfig({ ...config, maxPages: Number(e.target.value) })}
                  />
                </label>
                <label className="space-y-0.5 block">
                  <span className="card-label block">Hours Old (0=all)</span>
                  <input
                    type="number"
                    min={0}
                    max={720}
                    className="input-dense w-full font-mono text-right"
                    value={config.hoursOld}
                    onChange={(e) => setConfig({ ...config, hoursOld: Number(e.target.value) })}
                  />
                </label>
                <label className="space-y-0.5 block">
                  <span className="card-label block">Min Delay (ms)</span>
                  <input
                    type="number"
                    min={0}
                    className="input-dense w-full font-mono text-right"
                    value={config.minDelayMs}
                    onChange={(e) => setConfig({ ...config, minDelayMs: Number(e.target.value) })}
                  />
                </label>
                <label className="space-y-0.5 block">
                  <span className="card-label block">Max Delay (ms)</span>
                  <input
                    type="number"
                    min={0}
                    className="input-dense w-full font-mono text-right"
                    value={config.maxDelayMs}
                    onChange={(e) => setConfig({ ...config, maxDelayMs: Number(e.target.value) })}
                  />
                </label>
                <label className="space-y-0.5 block">
                  <span className="card-label block">Page Delay (ms)</span>
                  <input
                    type="number"
                    min={0}
                    className="input-dense w-full font-mono text-right"
                    value={config.pageDelayMs}
                    onChange={(e) => setConfig({ ...config, pageDelayMs: Number(e.target.value) })}
                  />
                </label>
                <label className="space-y-0.5 block">
                  <span className="card-label block">Max Retries</span>
                  <input
                    type="number"
                    min={0}
                    max={10}
                    className="input-dense w-full font-mono text-right"
                    value={config.maxRetries}
                    onChange={(e) => setConfig({ ...config, maxRetries: Number(e.target.value) })}
                  />
                </label>
              </div>
            </div>
          </Panel>

          {/* ai provider settings panel */}
          <Panel
            title="AI Provider Settings (OpenAI-Compatible)"
            meta={<span className="font-mono">{config.aiModel || 'Not set'}</span>}
            collapsible
            defaultOpen={config.extractorMode === 'AI'}
          >
            <div className="space-y-2.5">
              <div className="flex flex-wrap items-center gap-1.5">
                <span className="text-[11px] text-[#6B7280] mr-1">Presets:</span>
                {AI_PRESETS.map((preset) => (
                  <button
                    key={preset.label}
                    type="button"
                    onClick={() =>
                      setConfig({
                        ...config,
                        aiBaseUrl: preset.baseUrl,
                        aiModel: preset.model,
                        aiTimeoutMs: preset.timeoutMs,
                      })
                    }
                    className="btn-secondary py-0.5 px-2 text-[11px]"
                  >
                    {preset.label}
                  </button>
                ))}
              </div>
              <div className="grid grid-cols-1 md:grid-cols-2 xl:grid-cols-4 gap-2">
                <label className="space-y-0.5 block">
                  <span className="card-label block">Base URL</span>
                  <input
                    type="text"
                    className="input-dense w-full font-mono"
                    value={config.aiBaseUrl ?? ''}
                    onChange={(e) => setConfig({ ...config, aiBaseUrl: e.target.value })}
                  />
                </label>
                <label className="space-y-0.5 block">
                  <span className="card-label block">Model ID</span>
                  <input
                    type="text"
                    className="input-dense w-full font-mono"
                    value={config.aiModel ?? ''}
                    onChange={(e) => setConfig({ ...config, aiModel: e.target.value })}
                  />
                </label>
                <label className="space-y-0.5 block">
                  <span className="card-label block">API Key (blank for local)</span>
                  <input
                    type="password"
                    placeholder="sk-... (optional)"
                    className="input-dense w-full font-mono"
                    value={config.aiApiKey ?? ''}
                    onChange={(e) => setConfig({ ...config, aiApiKey: e.target.value })}
                  />
                </label>
                <label className="space-y-0.5 block">
                  <span className="card-label block">Timeout (ms)</span>
                  <input
                    type="number"
                    min={2000}
                    className="input-dense w-full font-mono text-right"
                    value={config.aiTimeoutMs ?? 45000}
                    onChange={(e) => setConfig({ ...config, aiTimeoutMs: Number(e.target.value) })}
                  />
                </label>
              </div>
            </div>
          </Panel>

          {/* regex skill rules editor */}
          <RegexRulesEditor
            regexDrafts={regexDrafts}
            allowUnknownSkillTags={config.allowUnknownSkillTags ?? false}
            saving={saving}
            onChangeDrafts={setRegexDrafts}
            onToggleAllowUnknown={(allow) => setConfig({ ...config, allowUnknownSkillTags: allow })}
            onResetDefaults={() => void handleResetDefaultRegexSkills()}
          />

          {/* proxy list sources */}
          <Panel
            title="Proxy List Source URLs"
            meta={<span className="font-mono">{parseLineList(proxySourcesText).length} feeds</span>}
            collapsible
            defaultOpen={false}
          >
            <label className="block space-y-1">
              <span className="card-label block">One proxy feed URL per line</span>
              <textarea
                rows={4}
                className="input-dense w-full font-mono"
                value={proxySourcesText}
                onChange={(e) => setProxySourcesText(e.target.value)}
              />
            </label>
          </Panel>
        </form>
      )}

      {/* database maintenance */}
      <DatabaseMaintenancePanel
        disabled={Boolean(status?.running || status?.extracting)}
        disabledReason={purgeDisabledReason}
        purging={purging}
        onPurge={handlePurge}
      />
    </div>
  );
}
