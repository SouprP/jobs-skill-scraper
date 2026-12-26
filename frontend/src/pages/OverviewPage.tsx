import { useCallback, useEffect, useRef, useState } from 'react';
import { AlertTriangle, ArrowRight, Play, RefreshCw, Square } from 'lucide-react';
import {
  api,
  formatRelativeTime,
  formatSkillLabel,
  summarizeSourceModes,
} from '../api/client';
import type {
  GraphStatsResponse,
  PageId,
  ScraperStatusResponse,
  SkillCountView,
} from '../api/types';
import { FeedbackBanner, type FeedbackMessage } from '../components/FeedbackBanner';
import { FilterBar, type FilterValues } from '../components/FilterBar';
import { Panel } from '../components/Panel';
import { TopSkillsChart } from '../components/TopSkillsChart';
import { useCountdown } from '../components/useCountdown';

interface OverviewPageProps {
  status: ScraperStatusResponse | null;
  onRefreshStatus: () => void;
  onNavigate: (page: PageId) => void;
  onInspectSkillInGraph: (skillId: string) => void;
  onViewJobsForSkill: (skillId: string) => void;
}

/**
 * Main telemetry dashboard showing Neo4j KPIs, sortable top-skills table, source breakdown, and last scrape stats.
 */
export function OverviewPage({
  status,
  onRefreshStatus,
  onNavigate,
  onInspectSkillInGraph,
  onViewJobsForSkill,
}: OverviewPageProps) {
  const [filters, setFilters] = useState<FilterValues>({
    seniority: '',
    source: '',
    hoursOld: '',
  });
  const [stats, setStats] = useState<GraphStatsResponse | null>(null);
  const [topSkills, setTopSkills] = useState<SkillCountView[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [feedback, setFeedback] = useState<FeedbackMessage | null>(null);
  const [triggering, setTriggering] = useState(false);

  const nextScrapeCountdown = useCountdown(
    status?.autoScheduleEnabled,
    status?.nextScheduledScrapeAt
  );

  const loadData = useCallback(
    async (silent = false) => {
      if (!silent) setLoading(true);
      setError(null);
      try {
        const hoursOld = filters.hoursOld ? Number(filters.hoursOld) : undefined;
        const [statsData, skillsData] = await Promise.all([
          api.getStats({
            seniority: filters.seniority || undefined,
            source: filters.source || undefined,
            hoursOld,
          }),
          api.getTopSkills({
            limit: 20,
            seniority: filters.seniority || undefined,
            source: filters.source || undefined,
            hoursOld,
          }),
        ]);
        setStats(statsData);
        setTopSkills(skillsData);
      } catch (err) {
        setError(err instanceof Error ? err.message : 'Failed to load dashboard data');
      } finally {
        if (!silent) setLoading(false);
      }
    },
    [filters.seniority, filters.source, filters.hoursOld]
  );

  useEffect(() => {
    void loadData(false);
  }, [loadData]);

  // debounce silent refreshes as the redis extraction worker persists new jobs
  const lastExtractedRef = useRef<number | null>(null);
  useEffect(() => {
    const count = status?.extractedInSession;
    if (count === undefined) return;
    if (lastExtractedRef.current === null) {
      lastExtractedRef.current = count;
      return;
    }
    if (count !== lastExtractedRef.current) {
      lastExtractedRef.current = count;
      const timer = window.setTimeout(() => {
        void loadData(true);
      }, 600);
      return () => window.clearTimeout(timer);
    }
  }, [status?.extractedInSession, loadData]);

  const handleQuickRun = async () => {
    setTriggering(true);
    setFeedback(null);
    try {
      const res = await api.triggerScrape();
      setFeedback({ type: res.started ? 'info' : 'err', text: res.message });
      onRefreshStatus();
    } catch (err) {
      setFeedback({
        type: 'err',
        text: err instanceof Error ? err.message : 'Failed to start scrape',
      });
    } finally {
      setTriggering(false);
    }
  };

  const handleStopScrape = async () => {
    setTriggering(true);
    setFeedback(null);
    try {
      const res = await api.stopScrape();
      setFeedback({ type: res.stopped ? 'info' : 'err', text: res.message });
      onRefreshStatus();
    } catch (err) {
      setFeedback({
        type: 'err',
        text: err instanceof Error ? err.message : 'Failed to stop scrape',
      });
    } finally {
      setTriggering(false);
    }
  };

  const lastSummary = status?.lastRunSummary;
  const modeSummary = status
    ? summarizeSourceModes(status.sourceModes, status.activeProxyMode)
    : null;
  const sourceEntries = stats ? Object.entries(stats.jobsBySource) : [];
  const maxSourceCount = Math.max(...sourceEntries.map(([, v]) => v), 1);

  return (
    <div className="space-y-2.5">
      {/* compact header bar */}
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex items-baseline gap-2.5">
          <h2 className="text-base font-bold text-[#1F2937]">Overview</h2>
          <span className="text-xs text-[#6B7280]">
            Neo4j skill demand &amp; live ingestion telemetry
          </span>
        </div>
        <div className="flex items-center gap-1.5">
          <button
            type="button"
            onClick={() => void loadData(false)}
            disabled={loading}
            className="btn-secondary"
          >
            <RefreshCw className={`w-3.5 h-3.5 ${loading ? 'animate-spin' : ''}`} />
            Refresh
          </button>
          {status?.running ? (
            <button
              type="button"
              onClick={() => void handleStopScrape()}
              disabled={triggering}
              className="btn-danger"
            >
              <Square className="w-3 h-3 fill-current" />
              Stop Scrape
            </button>
          ) : (
            <button
              type="button"
              onClick={() => void handleQuickRun()}
              disabled={triggering}
              className="btn-primary"
            >
              <Play className="w-3 h-3" />
              Run Scrape
            </button>
          )}
        </div>
      </div>

      <FeedbackBanner feedback={feedback} onDismiss={() => setFeedback(null)} />

      {/* 6-tile dense kpi strip */}
      <div className="dense-grid">
        <div className="card">
          <div className="card-label">Matching Jobs</div>
          <div className="card-value font-mono mt-0.5">
            {stats ? stats.totalJobs.toLocaleString() : '—'}
          </div>
          <div className="text-[11px] text-[#6B7280] mt-0.5">
            {sourceEntries.length > 0 ? `${sourceEntries.length} active sources` : 'No jobs yet'}
          </div>
        </div>

        <div className="card">
          <div className="card-label">Unique Skills</div>
          <div className="card-value font-mono mt-0.5">
            {stats ? stats.totalSkills.toLocaleString() : '—'}
          </div>
          <div className="text-[11px] text-[#6B7280] mt-0.5">Canonical graph nodes</div>
        </div>

        <div className="card">
          <div className="card-label">Companies</div>
          <div className="card-value font-mono mt-0.5">
            {stats ? stats.totalCompanies.toLocaleString() : '—'}
          </div>
          <div className="text-[11px] text-[#6B7280] mt-0.5">Distinct employers</div>
        </div>

        <div className="card">
          <div className="card-label">Top Demanded Skill</div>
          <div className="card-value truncate mt-0.5">
            {topSkills[0] ? formatSkillLabel(topSkills[0].id) : '—'}
          </div>
          <div className="text-[11px] delta-up font-medium mt-0.5">
            {topSkills[0]
              ? `${topSkills[0].jobCount.toLocaleString()} jobs${
                  stats && stats.totalJobs > 0
                    ? ` (${((topSkills[0].jobCount / stats.totalJobs) * 100).toFixed(0)}%)`
                    : ''
                }`
              : 'No data'}
          </div>
        </div>

        <div className="card" title={modeSummary?.detail}>
          <div className="card-label">Pipeline &amp; Routing</div>
          <div className="card-value font-mono mt-0.5">
            {status ? `${status.extractorMode} / ${modeSummary?.label ?? '—'}` : '—'}
          </div>
          <div className="text-[11px] text-[#6B7280] font-mono mt-0.5">
            Q:{status?.extractionQueueSize ?? 0} · Done:{status?.extractedInSession ?? 0}
          </div>
        </div>

        <div className="card">
          <div className="card-label">Auto-Schedule</div>
          <div
            className={`card-value font-mono mt-0.5 ${
              status?.autoScheduleEnabled ? 'text-[#1D4ED8]' : 'text-[#6B7280]'
            }`}
          >
            {status ? (status.autoScheduleEnabled ? nextScrapeCountdown : 'Manual') : '—'}
          </div>
          <div className="text-[11px] text-[#6B7280] mt-0.5">
            Last: {lastSummary ? formatRelativeTime(lastSummary.finishedAt) : 'none'}
          </div>
        </div>
      </div>

      <FilterBar
        values={filters}
        onChange={setFilters}
        showHoursOld
        onReset={() => setFilters({ seniority: '', source: '', hoursOld: '' })}
      />

      {error && (
        <div
          role="alert"
          className="card bg-[#FEF2F2] border-[#FECACA] text-xs text-[#991B1B] flex items-center gap-2"
        >
          <AlertTriangle className="w-3.5 h-3.5 text-[#DC2626] shrink-0" />
          <span>{error}</span>
        </div>
      )}

      {/* multi-panel 12-col grid */}
      <div className="grid grid-cols-1 xl:grid-cols-12 gap-2.5 items-start">
        <div className="xl:col-span-8">
          <Panel
            title="Top Demanded Skills"
            meta={<span>Click row to inspect in graph</span>}
            actions={
              <button
                type="button"
                onClick={() => onNavigate('graph')}
                className="inline-flex items-center gap-1 text-[11px] font-semibold text-[#1D4ED8] hover:underline cursor-pointer"
              >
                Skill Graph <ArrowRight className="w-3 h-3" />
              </button>
            }
            collapsible
            noBodyPadding
          >
            {loading ? (
              <div className="py-8 text-center text-xs text-[#6B7280]">Loading skills...</div>
            ) : (
              <TopSkillsChart
                skills={topSkills}
                totalJobs={stats?.totalJobs}
                onSelectSkill={onInspectSkillInGraph}
              />
            )}
          </Panel>
        </div>

        <div className="xl:col-span-4 space-y-2.5">
          {/* small-multiples source breakdown (only shown when real data exists) */}
          {sourceEntries.length > 0 && (
            <Panel
              title="Jobs by Source"
              meta={<span className="font-mono">{stats?.totalJobs.toLocaleString()} total</span>}
              collapsible
            >
              <div className="space-y-2">
                {sourceEntries.map(([sourceName, count]) => {
                  const pct = Math.max(2, Math.round((count / maxSourceCount) * 100));
                  const share =
                    stats && stats.totalJobs > 0
                      ? ((count / stats.totalJobs) * 100).toFixed(1)
                      : '0.0';
                  return (
                    <div key={sourceName} className="space-y-0.5">
                      <div className="flex items-center justify-between text-xs">
                        <span className="font-medium text-[#1F2937]">{sourceName}</span>
                        <span className="font-mono text-[#4B5563]">
                          {count.toLocaleString()}{' '}
                          <span className="text-[#6B7280]">({share}%)</span>
                        </span>
                      </div>
                      <div className="h-1.5 w-full bg-[#E5E7EB] rounded-[2px] overflow-hidden">
                        <div className="h-full bg-[#3B82F6]" style={{ width: `${pct}%` }} />
                      </div>
                    </div>
                  );
                })}
              </div>
            </Panel>
          )}

          {/* last scrape run compact table */}
          <Panel
            title="Last Scrape Run"
            meta={
              lastSummary ? (
                <span>{formatRelativeTime(lastSummary.finishedAt)}</span>
              ) : undefined
            }
            actions={
              <button
                type="button"
                onClick={() => onNavigate('scraper')}
                className="text-[11px] font-semibold text-[#1D4ED8] hover:underline cursor-pointer"
              >
                Controls →
              </button>
            }
            collapsible
            noBodyPadding
          >
            {lastSummary ? (
              <div className="overflow-x-auto">
                <table className="table">
                  <thead>
                    <tr>
                      <th>Source</th>
                      <th>Queued</th>
                      <th>Dup</th>
                      <th>Sen</th>
                      <th>Status</th>
                    </tr>
                  </thead>
                  <tbody>
                    {Object.entries(lastSummary.sources).map(([key, s]) => (
                      <tr key={key} title={s.lastError ?? undefined}>
                        <td className="font-medium text-[#1F2937]">{s.sourceName}</td>
                        <td className="font-mono delta-up font-medium">+{s.queued}</td>
                        <td className="font-mono text-[#6B7280]">{s.skippedDuplicates}</td>
                        <td className="font-mono text-[#6B7280]">{s.skippedSeniority}</td>
                        <td>
                          <span
                            className={`text-[11px] font-semibold ${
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
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            ) : (
              <p className="text-xs text-[#6B7280] p-3">
                No scrape run completed in this backend session yet.
              </p>
            )}
          </Panel>

          {/* quick skill filter */}
          <Panel title="Quick Skill Filter" collapsible>
            {topSkills.length === 0 ? (
              <p className="text-xs text-[#6B7280]">No skills indexed yet.</p>
            ) : (
              <div className="flex flex-wrap gap-1">
                {topSkills.slice(0, 12).map((skill) => (
                  <button
                    key={skill.id}
                    type="button"
                    onClick={() => onViewJobsForSkill(skill.id)}
                    className="px-2 py-0.5 rounded text-[11px] bg-[#F9FAFB] hover:bg-[#EFF6FF] hover:text-[#1D4ED8] hover:border-[#BFDBFE] border border-[#E5E7EB] text-[#1F2937] transition-colors cursor-pointer"
                  >
                    {formatSkillLabel(skill.id)}{' '}
                    <span className="font-mono text-[#6B7280] ml-0.5">{skill.jobCount}</span>
                  </button>
                ))}
              </div>
            )}
          </Panel>
        </div>
      </div>
    </div>
  );
}
