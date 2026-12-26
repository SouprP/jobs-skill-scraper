import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  AlertTriangle,
  ArrowDown,
  ArrowUp,
  Briefcase,
  RefreshCw,
  X,
} from 'lucide-react';
import { api, formatSkillLabel } from '../api/client';
import type { RelatedSkillView, SkillGraphResponse } from '../api/types';
import { FilterBar, type FilterValues } from '../components/FilterBar';
import { Panel } from '../components/Panel';
import { SkillGraphCanvas } from '../components/SkillGraphCanvas';

interface SkillGraphPageProps {
  initialSkillId: string | null;
  onClearInitialSkill: () => void;
  onViewJobsForSkill: (skillId: string) => void;
}

type RelatedSortKey = 'skill' | 'weight' | 'jobCount';

/**
 * Interactive skill co-occurrence graph explorer paired with a sortable related-skills inspector.
 */
export function SkillGraphPage({
  initialSkillId,
  onClearInitialSkill,
  onViewJobsForSkill,
}: SkillGraphPageProps) {
  const [filters, setFilters] = useState<FilterValues>({
    seniority: '',
    source: '',
    hoursOld: '',
    limit: 50,
    minWeight: 2,
  });
  const [spacing, setSpacing] = useState(1.3);
  const [showEmptyNodes, setShowEmptyNodes] = useState(true);
  const [graph, setGraph] = useState<SkillGraphResponse>({ nodes: [], edges: [] });
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const [selectedSkillId, setSelectedSkillId] = useState<string | null>(initialSkillId);
  const [relatedSkills, setRelatedSkills] = useState<RelatedSkillView[]>([]);
  const [loadingRelated, setLoadingRelated] = useState(false);
  const [relSortKey, setRelSortKey] = useState<RelatedSortKey>('weight');
  const [relSortDir, setRelSortDir] = useState<'asc' | 'desc'>('desc');

  // consume one-shot skill focus when drilling down from overview
  useEffect(() => {
    if (initialSkillId) {
      setSelectedSkillId(initialSkillId);
      onClearInitialSkill();
    }
  }, [initialSkillId, onClearInitialSkill]);

  const hoursOld = filters.hoursOld ? Number(filters.hoursOld) : undefined;
  const hasActiveScopeFilter = Boolean(filters.seniority || filters.source || hoursOld);

  const loadGraph = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      // limit=0 in the dropdown represents "all"
      const effectiveLimit = filters.limit === 0 ? 50_000 : (filters.limit ?? 50);
      const data = await api.getSkillGraph({
        limit: effectiveLimit,
        minWeight: filters.minWeight ?? 2,
        seniority: filters.seniority || undefined,
        source: filters.source || undefined,
        hoursOld,
        includeEmpty: showEmptyNodes,
      });
      setGraph(data);
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Failed to load skill graph');
    } finally {
      setLoading(false);
    }
  }, [filters.limit, filters.minWeight, filters.seniority, filters.source, hoursOld, showEmptyNodes]);

  useEffect(() => {
    void loadGraph();
  }, [loadGraph]);

  useEffect(() => {
    if (!selectedSkillId) {
      setRelatedSkills([]);
      return;
    }
    let cancelled = false;
    setLoadingRelated(true);
    api
      .getRelatedSkills(selectedSkillId, {
        limit: 20,
        seniority: filters.seniority || undefined,
        source: filters.source || undefined,
        hoursOld,
      })
      .then((res) => {
        if (!cancelled) setRelatedSkills(res);
      })
      .catch(() => {
        if (!cancelled) setRelatedSkills([]);
      })
      .finally(() => {
        if (!cancelled) setLoadingRelated(false);
      });
    return () => {
      cancelled = true;
    };
  }, [selectedSkillId, filters.seniority, filters.source, hoursOld]);

  // optionally hide isolated / 0-job nodes without refetching from neo4j
  const displayGraph = useMemo<SkillGraphResponse>(() => {
    if (showEmptyNodes) {
      return graph;
    }
    const connectedIds = new Set<string>();
    for (const e of graph.edges) {
      connectedIds.add(e.source);
      connectedIds.add(e.target);
    }
    return {
      nodes: graph.nodes.filter((n) => n.jobCount > 0 && connectedIds.has(n.id)),
      edges: graph.edges,
    };
  }, [graph, showEmptyNodes]);

  const visibleNodeIds = useMemo(
    () => new Set(displayGraph.nodes.map((n) => n.id)),
    [displayGraph.nodes]
  );

  const selectedNode =
    displayGraph.nodes.find((n) => n.id === selectedSkillId) ??
    graph.nodes.find((n) => n.id === selectedSkillId);

  const minWeight = filters.minWeight ?? 1;

  const toggleRelSort = (key: RelatedSortKey) => {
    if (relSortKey === key) {
      setRelSortDir((d) => (d === 'asc' ? 'desc' : 'asc'));
    } else {
      setRelSortKey(key);
      setRelSortDir(key === 'skill' ? 'asc' : 'desc');
    }
  };

  const sortedRelated = useMemo(() => {
    const copy = [...relatedSkills];
    copy.sort((a, b) => {
      let cmp = 0;
      if (relSortKey === 'skill') {
        cmp = formatSkillLabel(a.id).localeCompare(formatSkillLabel(b.id));
      } else if (relSortKey === 'weight') {
        cmp = a.weight - b.weight;
      } else {
        cmp = a.jobCount - b.jobCount;
      }
      return relSortDir === 'asc' ? cmp : -cmp;
    });
    return copy;
  }, [relatedSkills, relSortKey, relSortDir]);

  const renderSortIcon = (key: RelatedSortKey) => {
    if (relSortKey !== key) return null;
    return relSortDir === 'asc' ? (
      <ArrowUp className="w-3 h-3 inline ml-0.5 text-[#1D4ED8]" />
    ) : (
      <ArrowDown className="w-3 h-3 inline ml-0.5 text-[#1D4ED8]" />
    );
  };

  return (
    <div className="space-y-2.5">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex items-baseline gap-2.5">
          <h2 className="text-base font-bold text-[#1F2937]">Skill Co-Occurrence Graph</h2>
          <span className="text-xs text-[#6B7280] font-mono">
            {displayGraph.nodes.length} nodes · {displayGraph.edges.length} edges
          </span>
        </div>
        <button
          type="button"
          onClick={() => void loadGraph()}
          disabled={loading}
          className="btn-secondary"
        >
          <RefreshCw className={`w-3.5 h-3.5 ${loading ? 'animate-spin' : ''}`} />
          Reload
        </button>
      </div>

      <FilterBar
        values={filters}
        onChange={setFilters}
        showHoursOld
        showLimit
        limitOptions={[15, 30, 50, 100, 250, 500, 0]}
        showMinWeight
        onReset={() => {
          setFilters({ seniority: '', source: '', hoursOld: '', limit: 0, minWeight: 2 });
          setSpacing(1.3);
          setShowEmptyNodes(true);
        }}
      />

      {/* compact layout controls */}
      <div className="card py-1.5 px-2.5 flex flex-wrap items-center gap-4 text-xs text-[#4B5563]">
        <label className="flex items-center gap-2">
          <span className="text-[#6B7280]">Node Spacing</span>
          <input
            type="range"
            min={0.7}
            max={2.5}
            step={0.1}
            value={spacing}
            onChange={(e) => setSpacing(Number(e.target.value))}
            className="w-36 accent-[#3B82F6] cursor-pointer"
          />
          <span className="font-mono font-semibold text-[#1D4ED8] w-9">{spacing.toFixed(1)}×</span>
        </label>

        <label className="inline-flex items-center gap-1.5 cursor-pointer ml-auto">
          <input
            type="checkbox"
            checked={showEmptyNodes}
            onChange={(e) => setShowEmptyNodes(e.target.checked)}
            className="accent-[#3B82F6]"
          />
          <span>Include unconnected / 0-job nodes</span>
        </label>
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

      <div className="grid grid-cols-1 xl:grid-cols-12 gap-2.5 items-start">
        <div className="xl:col-span-8">
          <Panel
            title="Co-Occurrence Network"
            meta={<span>{hasActiveScopeFilter ? 'Filtered scope' : 'All jobs'}</span>}
            noBodyPadding
          >
            {loading ? (
              <div className="h-[600px] flex items-center justify-center text-xs text-[#6B7280]">
                Loading graph from Neo4j...
              </div>
            ) : (
              <SkillGraphCanvas
                graph={displayGraph}
                spacing={spacing}
                selectedSkillId={selectedSkillId}
                onSelectSkill={setSelectedSkillId}
              />
            )}
          </Panel>
        </div>

        {/* related skills inspector */}
        <div className="xl:col-span-4">
          <Panel
            title={selectedSkillId ? formatSkillLabel(selectedSkillId) : 'Skill Inspector'}
            meta={
              selectedSkillId ? (
                <span className="font-mono">
                  {selectedNode ? `${selectedNode.jobCount} jobs` : selectedSkillId}
                </span>
              ) : undefined
            }
            actions={
              selectedSkillId ? (
                <button
                  type="button"
                  onClick={() => setSelectedSkillId(null)}
                  aria-label="Clear selected skill"
                  className="p-0.5 text-[#6B7280] hover:text-[#1F2937] rounded hover:bg-[#E5E7EB]/70 cursor-pointer"
                >
                  <X className="w-3.5 h-3.5" />
                </button>
              ) : undefined
            }
            collapsible
            noBodyPadding
          >
            {selectedSkillId ? (
              <div className="flex flex-col max-h-[600px]">
                <div className="px-2.5 py-2 border-b border-[#E5E7EB] flex items-center justify-between gap-2 bg-white">
                  <span className="text-[11px] font-mono text-[#6B7280] truncate">
                    id: {selectedSkillId} · {hasActiveScopeFilter ? 'Filtered' : 'All jobs'}
                  </span>
                  <button
                    type="button"
                    onClick={() => onViewJobsForSkill(selectedSkillId)}
                    className="btn-primary py-1 px-2 text-[11px] shrink-0"
                  >
                    <Briefcase className="w-3 h-3" />
                    View Jobs
                  </button>
                </div>

                <div className="flex-1 overflow-y-auto">
                  {loadingRelated ? (
                    <p className="text-xs text-[#6B7280] p-3">Loading co-occurrences...</p>
                  ) : sortedRelated.length === 0 ? (
                    <p className="text-xs text-[#6B7280] p-3">
                      No co-occurring skills found for the active filters.
                    </p>
                  ) : (
                    <table className="table">
                      <thead>
                        <tr>
                          <th
                            aria-sort={
                              relSortKey === 'skill'
                                ? relSortDir === 'asc'
                                  ? 'ascending'
                                  : 'descending'
                                : 'none'
                            }
                          >
                            <button
                              type="button"
                              onClick={() => toggleRelSort('skill')}
                              className="inline-flex items-center hover:text-[#1F2937] cursor-pointer"
                            >
                              Co-Occurring Skill {renderSortIcon('skill')}
                            </button>
                          </th>
                          <th
                            aria-sort={
                              relSortKey === 'weight'
                                ? relSortDir === 'asc'
                                  ? 'ascending'
                                  : 'descending'
                                : 'none'
                            }
                          >
                            <button
                              type="button"
                              onClick={() => toggleRelSort('weight')}
                              className="inline-flex items-center hover:text-[#1F2937] cursor-pointer ml-auto"
                            >
                              Edge {renderSortIcon('weight')}
                            </button>
                          </th>
                          <th
                            aria-sort={
                              relSortKey === 'jobCount'
                                ? relSortDir === 'asc'
                                  ? 'ascending'
                                  : 'descending'
                                : 'none'
                            }
                          >
                            <button
                              type="button"
                              onClick={() => toggleRelSort('jobCount')}
                              className="inline-flex items-center hover:text-[#1F2937] cursor-pointer ml-auto"
                            >
                              Jobs {renderSortIcon('jobCount')}
                            </button>
                          </th>
                        </tr>
                      </thead>
                      <tbody>
                        {sortedRelated.map((rel) => {
                          const hiddenReason =
                            rel.weight < minWeight
                              ? `< min ${minWeight}`
                              : !visibleNodeIds.has(rel.id)
                              ? 'outside limit'
                              : null;

                          return (
                            <tr
                              key={rel.id}
                              tabIndex={0}
                              onClick={() => setSelectedSkillId(rel.id)}
                              onKeyDown={(e) => {
                                if (e.key === 'Enter' || e.key === ' ') {
                                  e.preventDefault();
                                  setSelectedSkillId(rel.id);
                                }
                              }}
                              className="cursor-pointer"
                            >
                              <td className="text-left">
                                <div className="flex items-center gap-1.5">
                                  <span className="font-medium text-[#1F2937]">
                                    {formatSkillLabel(rel.id)}
                                  </span>
                                  {hiddenReason && (
                                    <span
                                      title="Hidden on canvas by current graph filters"
                                      className="text-[10px] px-1 rounded bg-[#F3F4F6] border border-[#E5E7EB] text-[#6B7280]"
                                    >
                                      {hiddenReason}
                                    </span>
                                  )}
                                </div>
                              </td>
                              <td className="font-mono font-semibold text-[#1D4ED8]">
                                {rel.weight}×
                              </td>
                              <td className="font-mono text-[#6B7280]">{rel.jobCount}</td>
                            </tr>
                          );
                        })}
                      </tbody>
                    </table>
                  )}
                </div>
              </div>
            ) : (
              <div className="p-6 text-center text-xs text-[#6B7280] leading-relaxed">
                Click any skill node in the network to inspect its co-occurrence counts and jump to
                matching postings.
              </div>
            )}
          </Panel>
        </div>
      </div>
    </div>
  );
}
