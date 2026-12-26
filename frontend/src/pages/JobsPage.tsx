import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  AlertTriangle,
  ArrowDown,
  ArrowUp,
  ExternalLink,
  RefreshCw,
  Search,
  Trash2,
  X,
} from 'lucide-react';
import { api, formatRelativeTime, formatSkillLabel } from '../api/client';
import type { JobSummaryView } from '../api/types';
import { FeedbackBanner, type FeedbackMessage } from '../components/FeedbackBanner';
import { FilterBar, type FilterValues } from '../components/FilterBar';
import { Panel } from '../components/Panel';

interface JobsPageProps {
  initialSkillFilter: string;
  onClearInitialSkill: () => void;
}

type JobSortKey = 'title' | 'seniority' | 'source' | 'skills' | 'posted';

const SENIORITY_ORDER: Record<string, number> = {
  INTERN: 1,
  JUNIOR: 2,
  MID: 3,
  SENIOR: 4,
  LEAD: 5,
  UNKNOWN: 6,
};

const SENIORITY_BADGE: Record<string, string> = {
  INTERN: 'bg-[#EFF6FF] text-[#1D4ED8] border-[#BFDBFE]',
  JUNIOR: 'bg-[#ECFDF5] text-[#047857] border-[#A7F3D0]',
  MID: 'bg-[#F5F3FF] text-[#5B21B6] border-[#DDD6FE]',
  SENIOR: 'bg-[#FFFBEB] text-[#B45309] border-[#FDE68A]',
  LEAD: 'bg-[#FEF2F2] text-[#DC2626] border-[#FECACA]',
  UNKNOWN: 'bg-[#F3F4F6] text-[#4B5563] border-[#D1D5DB]',
};

/**
 * Searchable, sortable table of Neo4j job postings with multi-skill filtering and single/bulk deletion.
 */
export function JobsPage({ initialSkillFilter, onClearInitialSkill }: JobsPageProps) {
  const [filters, setFilters] = useState<FilterValues>({
    seniority: '',
    source: '',
    hoursOld: '',
    limit: 100,
  });
  const [skillFilter, setSkillFilter] = useState(initialSkillFilter);
  const [debouncedSkillFilter, setDebouncedSkillFilter] = useState(initialSkillFilter);
  const [searchText, setSearchText] = useState('');
  const [jobs, setJobs] = useState<JobSummaryView[]>([]);
  const [sortKey, setSortKey] = useState<JobSortKey>('posted');
  const [sortDir, setSortDir] = useState<'asc' | 'desc'>('desc');
  const [selectedIds, setSelectedIds] = useState<Set<string>>(new Set());
  const [expandedSkillRows, setExpandedSkillRows] = useState<Set<string>>(new Set());
  const [deleting, setDeleting] = useState(false);
  const [confirmBulkDelete, setConfirmBulkDelete] = useState(false);
  const [feedback, setFeedback] = useState<FeedbackMessage | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    if (initialSkillFilter) {
      setSkillFilter(initialSkillFilter);
      setDebouncedSkillFilter(initialSkillFilter);
      onClearInitialSkill();
    }
  }, [initialSkillFilter, onClearInitialSkill]);

  // debounce free-typed skill tokens so we don't fire a neo4j query on every keystroke
  useEffect(() => {
    const id = window.setTimeout(() => {
      setDebouncedSkillFilter(skillFilter);
    }, 200);
    return () => window.clearTimeout(id);
  }, [skillFilter]);

  const activeSkills = useMemo(
    () =>
      skillFilter
        .split(',')
        .map((s) => s.trim())
        .filter(Boolean),
    [skillFilter]
  );

  const loadJobs = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const effectiveLimit = filters.limit === 0 ? 50_000 : (filters.limit ?? 100);
      const data = await api.getJobs({
        skill: debouncedSkillFilter.trim() || undefined,
        seniority: filters.seniority || undefined,
        source: filters.source || undefined,
        hoursOld: filters.hoursOld ? Number(filters.hoursOld) : undefined,
        limit: effectiveLimit,
      });
      setJobs(data);
      // drop any previously checked rows that are no longer in the filtered result
      const loadedIds = new Set(data.map((j) => j.hashId));
      setSelectedIds((prev) => {
        const next = new Set<string>();
        for (const id of prev) {
          if (loadedIds.has(id)) next.add(id);
        }
        return next;
      });
      setConfirmBulkDelete(false);
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Failed to load jobs');
    } finally {
      setLoading(false);
    }
  }, [filters.hoursOld, filters.limit, filters.seniority, filters.source, debouncedSkillFilter]);

  useEffect(() => {
    void loadJobs();
  }, [loadJobs]);

  const toggleSort = (key: JobSortKey) => {
    if (sortKey === key) {
      setSortDir((d) => (d === 'asc' ? 'desc' : 'asc'));
    } else {
      setSortKey(key);
      setSortDir(key === 'posted' || key === 'skills' ? 'desc' : 'asc');
    }
  };

  const visibleJobs = useMemo(() => {
    const q = searchText.trim().toLowerCase();
    const filtered = !q
      ? jobs
      : jobs.filter(
          (j) =>
            j.title.toLowerCase().includes(q) ||
            j.company.toLowerCase().includes(q) ||
            j.location.toLowerCase().includes(q) ||
            j.skills.some(
              (s) => s.toLowerCase().includes(q) || formatSkillLabel(s).toLowerCase().includes(q)
            )
        );

    const copy = [...filtered];
    copy.sort((a, b) => {
      let cmp = 0;
      if (sortKey === 'title') {
        cmp = a.title.localeCompare(b.title);
      } else if (sortKey === 'seniority') {
        cmp = (SENIORITY_ORDER[a.seniority] ?? 9) - (SENIORITY_ORDER[b.seniority] ?? 9);
      } else if (sortKey === 'source') {
        cmp = a.source.localeCompare(b.source);
      } else if (sortKey === 'skills') {
        cmp = a.skills.length - b.skills.length;
      } else {
        const ta = new Date(a.postedAt ?? a.scrapedAt ?? 0).getTime();
        const tb = new Date(b.postedAt ?? b.scrapedAt ?? 0).getTime();
        cmp = ta - tb;
      }
      return sortDir === 'asc' ? cmp : -cmp;
    });
    return copy;
  }, [jobs, searchText, sortKey, sortDir]);

  const visibleSelectedIds = useMemo(() => {
    const visibleSet = new Set(visibleJobs.map((j) => j.hashId));
    return Array.from(selectedIds).filter((id) => visibleSet.has(id));
  }, [visibleJobs, selectedIds]);

  const clearSkill = () => {
    setSkillFilter('');
    setDebouncedSkillFilter('');
  };

  /** Checks whether a skill ID or its formatted label matches a filter token (including underscore/space variants). */
  const skillMatchesToken = (skillId: string, token: string): boolean => {
    const s = skillId.toLowerCase();
    const label = formatSkillLabel(skillId).toLowerCase();
    const q = token.trim().toLowerCase();
    if (!q) return false;
    return (
      s === q ||
      s.includes(q) ||
      s.replace(/_/g, ' ').includes(q.replace(/_/g, ' ')) ||
      label.includes(q)
    );
  };

  const applySkillsImmediately = (tokens: string[]) => {
    const joined = tokens.join(', ');
    setSkillFilter(joined);
    setDebouncedSkillFilter(joined);
  };

  const removeSkillToken = (tokenToRemove: string) => {
    const target = tokenToRemove.trim().toLowerCase();
    applySkillsImmediately(activeSkills.filter((t) => t.toLowerCase() !== target));
  };

  /** Click adds a skill badge to the comma-separated filter; Shift+Click removes any matching token. */
  const handleSkillBadgeClick = (skillId: string, shiftKey: boolean) => {
    const normalized = skillId.trim().toLowerCase();
    if (shiftKey) {
      applySkillsImmediately(activeSkills.filter((t) => !skillMatchesToken(skillId, t)));
      return;
    }
    const alreadyExact = activeSkills.some((t) => t.toLowerCase() === normalized);
    if (!alreadyExact) {
      applySkillsImmediately([...activeSkills, skillId]);
    }
  };

  const toggleSelect = (hashId: string) => {
    setConfirmBulkDelete(false);
    setSelectedIds((prev) => {
      const next = new Set(prev);
      if (next.has(hashId)) next.delete(hashId);
      else next.add(hashId);
      return next;
    });
  };

  const toggleExpandSkills = (hashId: string) => {
    setExpandedSkillRows((prev) => {
      const next = new Set(prev);
      if (next.has(hashId)) next.delete(hashId);
      else next.add(hashId);
      return next;
    });
  };

  const allVisibleSelected =
    visibleJobs.length > 0 && visibleJobs.every((j) => selectedIds.has(j.hashId));

  const toggleSelectAllVisible = () => {
    setConfirmBulkDelete(false);
    if (allVisibleSelected) {
      setSelectedIds(new Set());
    } else {
      setSelectedIds(new Set(visibleJobs.map((j) => j.hashId)));
    }
  };

  const handleDeleteSingle = async (job: JobSummaryView) => {
    setDeleting(true);
    setFeedback(null);
    try {
      const res = await api.deleteJob(job.hashId);
      setSelectedIds((prev) => {
        const next = new Set(prev);
        next.delete(job.hashId);
        return next;
      });
      setFeedback({ type: 'ok', text: res.message });
      await loadJobs();
    } catch (err) {
      setFeedback({
        type: 'err',
        text: err instanceof Error ? err.message : 'Failed to delete job',
      });
    } finally {
      setDeleting(false);
    }
  };

  const handleBulkDelete = async () => {
    if (visibleSelectedIds.length === 0) return;
    setDeleting(true);
    setFeedback(null);
    try {
      const res = await api.deleteJobs(visibleSelectedIds);
      setSelectedIds(new Set());
      setConfirmBulkDelete(false);
      setFeedback({ type: 'ok', text: res.message });
      await loadJobs();
    } catch (err) {
      setFeedback({
        type: 'err',
        text: err instanceof Error ? err.message : 'Failed to delete selected jobs',
      });
    } finally {
      setDeleting(false);
    }
  };

  const renderSortIcon = (key: JobSortKey) => {
    if (sortKey !== key) return null;
    return sortDir === 'asc' ? (
      <ArrowUp className="w-3 h-3 inline ml-0.5 text-[#1D4ED8]" />
    ) : (
      <ArrowDown className="w-3 h-3 inline ml-0.5 text-[#1D4ED8]" />
    );
  };

  return (
    <div className="space-y-2.5">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex items-baseline gap-2.5">
          <h2 className="text-base font-bold text-[#1F2937]">Jobs Explorer</h2>
          <span className="text-xs text-[#6B7280] font-mono">
            {visibleJobs.length.toLocaleString()} postings
          </span>
        </div>
        <div className="flex items-center gap-1.5">
          {visibleSelectedIds.length > 0 &&
            (confirmBulkDelete ? (
              <div className="inline-flex items-center gap-1.5 bg-[#FEF2F2] border border-[#FECACA] rounded px-2 py-1 text-xs">
                <span className="text-[#991B1B] font-medium">
                  Delete {visibleSelectedIds.length}?
                </span>
                <button
                  type="button"
                  onClick={() => void handleBulkDelete()}
                  disabled={deleting}
                  className="btn-danger py-0.5 px-2 text-[11px]"
                >
                  Confirm
                </button>
                <button
                  type="button"
                  onClick={() => setConfirmBulkDelete(false)}
                  className="btn-secondary py-0.5 px-2 text-[11px]"
                >
                  Cancel
                </button>
              </div>
            ) : (
              <button
                type="button"
                onClick={() => setConfirmBulkDelete(true)}
                disabled={deleting}
                className="btn-danger"
              >
                <Trash2 className="w-3.5 h-3.5" />
                Delete ({visibleSelectedIds.length})
              </button>
            ))}
          <button
            type="button"
            onClick={() => void loadJobs()}
            disabled={loading}
            className="btn-secondary"
          >
            <RefreshCw className={`w-3.5 h-3.5 ${loading ? 'animate-spin' : ''}`} />
            Refresh
          </button>
        </div>
      </div>

      <FeedbackBanner feedback={feedback} onDismiss={() => setFeedback(null)} />

      <FilterBar
        values={filters}
        onChange={setFilters}
        showHoursOld
        showLimit
        limitOptions={[25, 50, 100, 250, 500, 0]}
        onReset={() => {
          setFilters({ seniority: '', source: '', hoursOld: '', limit: 100 });
          clearSkill();
          setSearchText('');
        }}
      />

      {/* search & multi-skill filter strip */}
      <div className="card py-1.5 px-2.5 space-y-1.5">
        <div className="flex flex-wrap items-center gap-2">
          <div className="relative flex-1 min-w-[200px]">
            <Search className="w-3.5 h-3.5 text-[#6B7280] absolute left-2.5 top-1/2 -translate-y-1/2" />
            <input
              type="text"
              value={searchText}
              onChange={(e) => setSearchText(e.target.value)}
              placeholder="Filter title, company, location, or skill..."
              className="input-dense w-full pl-8"
            />
          </div>

          <input
            type="text"
            value={skillFilter}
            onChange={(e) => setSkillFilter(e.target.value)}
            placeholder="Skills (comma-separated, e.g. java, rest, docker)"
            className="input-dense w-72 font-mono"
          />

          {activeSkills.map((token) => (
            <button
              key={token}
              type="button"
              onClick={() => removeSkillToken(token)}
              title={`Filter token "${token}" — click to remove`}
              className="inline-flex items-center gap-1 px-2 py-0.5 rounded text-xs bg-[#EFF6FF] text-[#1D4ED8] border border-[#BFDBFE] hover:bg-[#DBEAFE] cursor-pointer"
            >
              <span>{formatSkillLabel(token)}</span>
              <X className="w-3 h-3" />
            </button>
          ))}
          {activeSkills.length > 1 && (
            <button
              type="button"
              onClick={clearSkill}
              className="text-[11px] text-[#6B7280] hover:text-[#1F2937] px-1 cursor-pointer"
            >
              Clear all
            </button>
          )}
        </div>
        <p className="text-[11px] text-[#6B7280]">
          Click a skill tag to add to filter ·{' '}
          <kbd className="px-1 rounded bg-[#F3F4F6] border border-[#D1D5DB] text-[#1F2937] font-mono text-[10px]">
            Shift
          </kbd>{' '}
          + Click to remove.
        </p>
      </div>

      {error && (
        <div
          role="alert"
          className="card bg-[#FEF2F2] border-[#FECACA] text-xs text-[#991B1B] flex items-center gap-2"
        >
          <AlertTriangle className="w-3.5 h-3.5 text-[#DC2626] shrink-0" />
          <span>{error}</span>
        </div>
      )}

      {/* sortable data table */}
      <Panel
        title="Indexed Job Postings"
        meta={<span className="font-mono">{visibleJobs.length} rows</span>}
        noBodyPadding
      >
        <div className="overflow-x-auto">
          <table className="table">
            <thead>
              <tr>
                <th className="w-8 text-left">
                  <input
                    type="checkbox"
                    checked={allVisibleSelected}
                    onChange={toggleSelectAllVisible}
                    aria-label="Select all visible jobs"
                    className="accent-[#3B82F6] cursor-pointer"
                  />
                </th>
                <th
                  className="text-left"
                  aria-sort={
                    sortKey === 'title' ? (sortDir === 'asc' ? 'ascending' : 'descending') : 'none'
                  }
                >
                  <button
                    type="button"
                    onClick={() => toggleSort('title')}
                    className="inline-flex items-center hover:text-[#1F2937] cursor-pointer"
                  >
                    Role &amp; Company {renderSortIcon('title')}
                  </button>
                </th>
                <th
                  className="text-left"
                  aria-sort={
                    sortKey === 'seniority'
                      ? sortDir === 'asc'
                        ? 'ascending'
                        : 'descending'
                      : 'none'
                  }
                >
                  <button
                    type="button"
                    onClick={() => toggleSort('seniority')}
                    className="inline-flex items-center hover:text-[#1F2937] cursor-pointer"
                  >
                    Level {renderSortIcon('seniority')}
                  </button>
                </th>
                <th
                  className="text-left"
                  aria-sort={
                    sortKey === 'source'
                      ? sortDir === 'asc'
                        ? 'ascending'
                        : 'descending'
                      : 'none'
                  }
                >
                  <button
                    type="button"
                    onClick={() => toggleSort('source')}
                    className="inline-flex items-center hover:text-[#1F2937] cursor-pointer"
                  >
                    Source {renderSortIcon('source')}
                  </button>
                </th>
                <th
                  className="text-left"
                  aria-sort={
                    sortKey === 'skills'
                      ? sortDir === 'asc'
                        ? 'ascending'
                        : 'descending'
                      : 'none'
                  }
                >
                  <button
                    type="button"
                    onClick={() => toggleSort('skills')}
                    className="inline-flex items-center hover:text-[#1F2937] cursor-pointer"
                  >
                    Skills {renderSortIcon('skills')}
                  </button>
                </th>
                <th
                  aria-sort={
                    sortKey === 'posted'
                      ? sortDir === 'asc'
                        ? 'ascending'
                        : 'descending'
                      : 'none'
                  }
                >
                  <button
                    type="button"
                    onClick={() => toggleSort('posted')}
                    className="inline-flex items-center hover:text-[#1F2937] cursor-pointer ml-auto"
                  >
                    Posted {renderSortIcon('posted')}
                  </button>
                </th>
                <th className="w-8" />
              </tr>
            </thead>
            <tbody>
              {loading ? (
                <tr>
                  <td colSpan={7} className="py-10 text-center text-[#6B7280]">
                    Loading jobs from Neo4j...
                  </td>
                </tr>
              ) : visibleJobs.length === 0 ? (
                <tr>
                  <td colSpan={7} className="py-10 text-center text-[#6B7280]">
                    No job postings match the current filters.
                  </td>
                </tr>
              ) : (
                visibleJobs.map((job) => {
                  const isExpanded = expandedSkillRows.has(job.hashId);
                  const shownSkills = isExpanded ? job.skills : job.skills.slice(0, 10);
                  const hiddenCount = job.skills.length - shownSkills.length;

                  return (
                    <tr
                      key={job.hashId}
                      tabIndex={0}
                      className={selectedIds.has(job.hashId) ? 'bg-[#EFF6FF]/60' : undefined}
                    >
                      <td className="text-left align-top">
                        <input
                          type="checkbox"
                          checked={selectedIds.has(job.hashId)}
                          onChange={() => toggleSelect(job.hashId)}
                          aria-label={`Select ${job.title}`}
                          className="accent-[#3B82F6] cursor-pointer mt-0.5"
                        />
                      </td>
                      <td className="text-left align-top max-w-sm">
                        <div className="flex items-start gap-1">
                          {job.url ? (
                            <a
                              href={job.url}
                              target="_blank"
                              rel="noreferrer"
                              className="font-semibold text-[#1F2937] hover:text-[#1D4ED8] hover:underline inline-flex items-center gap-1"
                            >
                              <span>{job.title}</span>
                              <ExternalLink className="w-3 h-3 shrink-0 text-[#6B7280]" />
                            </a>
                          ) : (
                            <span className="font-semibold text-[#1F2937]">{job.title}</span>
                          )}
                        </div>
                        <div className="text-[11px] text-[#6B7280]">
                          {job.company || 'Unknown company'} · {job.location || 'Poland'}
                        </div>
                      </td>
                      <td className="text-left align-top whitespace-nowrap">
                        <span
                          className={`inline-block px-1.5 py-0.2 rounded text-[10px] font-semibold border ${
                            SENIORITY_BADGE[job.seniority] ?? SENIORITY_BADGE.UNKNOWN
                          }`}
                        >
                          {job.seniority}
                        </span>
                      </td>
                      <td className="text-left align-top whitespace-nowrap text-[#4B5563]">
                        {job.source}
                      </td>
                      <td className="text-left align-top">
                        <div className="flex flex-wrap gap-1 max-w-md">
                          {shownSkills.map((s) => {
                            const isMatch = activeSkills.some((token) =>
                              skillMatchesToken(s, token)
                            );
                            return (
                              <button
                                key={s}
                                type="button"
                                onClick={(e) => handleSkillBadgeClick(s, e.shiftKey)}
                                title={
                                  isMatch
                                    ? 'Shift+Click to remove from filter'
                                    : 'Click to add to filter · Shift+Click to remove'
                                }
                                className={`px-1.5 py-0.2 rounded text-[11px] border transition-colors cursor-pointer ${
                                  isMatch
                                    ? 'bg-[#EFF6FF] text-[#1D4ED8] border-[#93C5FD] font-medium'
                                    : 'bg-[#F9FAFB] text-[#374151] border-[#E5E7EB] hover:bg-[#F3F4F6] hover:border-[#D1D5DB]'
                                }`}
                              >
                                {formatSkillLabel(s)}
                              </button>
                            );
                          })}
                          {hiddenCount > 0 && (
                            <button
                              type="button"
                              onClick={() => toggleExpandSkills(job.hashId)}
                              className="px-1.5 py-0.2 rounded text-[11px] font-medium text-[#1D4ED8] hover:bg-[#EFF6FF] cursor-pointer"
                            >
                              +{hiddenCount}
                            </button>
                          )}
                          {isExpanded && job.skills.length > 10 && (
                            <button
                              type="button"
                              onClick={() => toggleExpandSkills(job.hashId)}
                              className="px-1.5 py-0.2 rounded text-[11px] text-[#6B7280] hover:text-[#1F2937] cursor-pointer"
                            >
                              Less
                            </button>
                          )}
                        </div>
                      </td>
                      <td
                        className="align-top whitespace-nowrap text-[#6B7280] font-mono"
                        title={job.postedAt ?? job.scrapedAt ?? ''}
                      >
                        {formatRelativeTime(job.postedAt ?? job.scrapedAt)}
                      </td>
                      <td className="align-top text-right">
                        <button
                          type="button"
                          onClick={() => void handleDeleteSingle(job)}
                          disabled={deleting}
                          aria-label={`Delete ${job.title}`}
                          title="Delete job from Neo4j & Redis"
                          className="p-1 text-[#6B7280] hover:text-[#DC2626] hover:bg-[#FEF2F2] rounded transition-colors cursor-pointer disabled:opacity-40"
                        >
                          <Trash2 className="w-3.5 h-3.5" />
                        </button>
                      </td>
                    </tr>
                  );
                })
              )}
            </tbody>
          </table>
        </div>
      </Panel>
    </div>
  );
}
