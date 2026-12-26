import { useMemo, useState } from 'react';
import { ArrowDown, ArrowUp } from 'lucide-react';
import { formatSkillLabel } from '../api/client';
import type { SkillCountView } from '../api/types';

interface TopSkillsChartProps {
  skills: SkillCountView[];
  totalJobs?: number;
  onSelectSkill?: (skillId: string) => void;
  emptyMessage?: string;
}

type SortKey = 'skill' | 'jobCount';
type SortDir = 'asc' | 'desc';

/** Sortable skill-demand table with inline relative bars and optional share-of-jobs column. */
export function TopSkillsChart({
  skills,
  totalJobs,
  onSelectSkill,
  emptyMessage = 'No skills recorded for the selected filters yet.',
}: TopSkillsChartProps) {
  const [sortKey, setSortKey] = useState<SortKey>('jobCount');
  const [sortDir, setSortDir] = useState<SortDir>('desc');

  const toggleSort = (key: SortKey) => {
    if (sortKey === key) {
      setSortDir((d) => (d === 'asc' ? 'desc' : 'asc'));
    } else {
      setSortKey(key);
      setSortDir(key === 'skill' ? 'asc' : 'desc');
    }
  };

  const sorted = useMemo(() => {
    const copy = [...skills];
    copy.sort((a, b) => {
      if (sortKey === 'skill') {
        const cmp = formatSkillLabel(a.id).localeCompare(formatSkillLabel(b.id));
        return sortDir === 'asc' ? cmp : -cmp;
      }
      const diff = a.jobCount - b.jobCount;
      // tie-break alphabetically so rows don't jump around when counts match
      if (diff !== 0) return sortDir === 'asc' ? diff : -diff;
      return a.id.localeCompare(b.id);
    });
    return copy;
  }, [skills, sortKey, sortDir]);

  if (skills.length === 0) {
    return (
      <div className="py-8 px-3 text-center text-xs text-[#6B7280]">{emptyMessage}</div>
    );
  }

  const maxCount = Math.max(...skills.map((s) => s.jobCount), 1);
  const showShare = typeof totalJobs === 'number' && totalJobs > 0;

  const renderSortIcon = (key: SortKey) => {
    if (sortKey !== key) return null;
    return sortDir === 'asc' ? (
      <ArrowUp className="w-3 h-3 inline ml-0.5 text-[#1D4ED8]" />
    ) : (
      <ArrowDown className="w-3 h-3 inline ml-0.5 text-[#1D4ED8]" />
    );
  };

  return (
    <div className="overflow-x-auto">
      <table className="table">
        <thead>
          <tr>
            <th className="w-9 text-left">#</th>
            <th
              className="text-left"
              aria-sort={
                sortKey === 'skill' ? (sortDir === 'asc' ? 'ascending' : 'descending') : 'none'
              }
            >
              <button
                type="button"
                onClick={() => toggleSort('skill')}
                className="inline-flex items-center hover:text-[#1F2937] cursor-pointer"
              >
                Skill {renderSortIcon('skill')}
              </button>
            </th>
            <th className="text-left hidden sm:table-cell">Canonical ID</th>
            <th className="w-40 hidden md:table-cell">Demand</th>
            <th
              aria-sort={
                sortKey === 'jobCount' ? (sortDir === 'asc' ? 'ascending' : 'descending') : 'none'
              }
            >
              <button
                type="button"
                onClick={() => toggleSort('jobCount')}
                className="inline-flex items-center hover:text-[#1F2937] cursor-pointer ml-auto"
              >
                Jobs {renderSortIcon('jobCount')}
              </button>
            </th>
            {showShare && <th className="w-16">Share</th>}
          </tr>
        </thead>
        <tbody>
          {sorted.map((skill, idx) => {
            const pctOfMax = Math.max(3, Math.round((skill.jobCount / maxCount) * 100));
            const sharePct = showShare
              ? Math.min(100, (skill.jobCount / totalJobs!) * 100)
              : 0;

            return (
              <tr
                key={skill.id}
                tabIndex={onSelectSkill ? 0 : undefined}
                onClick={() => onSelectSkill?.(skill.id)}
                onKeyDown={(e) => {
                  if (onSelectSkill && (e.key === 'Enter' || e.key === ' ')) {
                    e.preventDefault();
                    onSelectSkill(skill.id);
                  }
                }}
                className={onSelectSkill ? 'cursor-pointer' : undefined}
              >
                <td className="text-left font-mono text-[#6B7280]">{idx + 1}</td>
                <td className="text-left font-medium text-[#1F2937]">
                  {formatSkillLabel(skill.id)}
                </td>
                <td className="text-left font-mono text-[11px] text-[#6B7280] hidden sm:table-cell">
                  {skill.id}
                </td>
                <td className="hidden md:table-cell">
                  <div className="h-2 w-full bg-[#E5E7EB] rounded-[2px] overflow-hidden">
                    <div
                      className="h-full bg-[#3B82F6]"
                      style={{ width: `${pctOfMax}%` }}
                    />
                  </div>
                </td>
                <td className="font-mono font-semibold text-[#1F2937]">
                  {skill.jobCount.toLocaleString()}
                </td>
                {showShare && (
                  <td className="font-mono text-[#6B7280]">{sharePct.toFixed(1)}%</td>
                )}
              </tr>
            );
          })}
        </tbody>
      </table>
    </div>
  );
}
