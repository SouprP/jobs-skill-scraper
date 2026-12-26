import { RotateCcw } from 'lucide-react';
import { KNOWN_SOURCES, SENIORITY_LEVELS } from '../api/types';

export interface FilterValues {
  seniority: string;
  source: string;
  hoursOld?: string;
  limit?: number;
  minWeight?: number;
}

interface FilterBarProps {
  values: FilterValues;
  onChange: (next: FilterValues) => void;
  showHoursOld?: boolean;
  showLimit?: boolean;
  limitOptions?: number[];
  showMinWeight?: boolean;
  onReset?: () => void;
}

/** Shared filter bar for seniority, job board source, freshness window, min edge weight, and result limit. */
export function FilterBar({
  values,
  onChange,
  showHoursOld = false,
  showLimit = false,
  limitOptions = [25, 50, 100, 200],
  showMinWeight = false,
  onReset,
}: FilterBarProps) {
  return (
    <div className="card flex flex-wrap items-center gap-x-3 gap-y-2 py-1.5 px-2.5">
      <label className="flex items-center gap-1.5 text-xs text-[#6B7280]">
        <span>Seniority</span>
        <select
          className="input-dense"
          value={values.seniority}
          onChange={(e) => onChange({ ...values, seniority: e.target.value })}
        >
          <option value="">All levels</option>
          {SENIORITY_LEVELS.map((lvl) => (
            <option key={lvl} value={lvl}>
              {lvl}
            </option>
          ))}
        </select>
      </label>

      <label className="flex items-center gap-1.5 text-xs text-[#6B7280]">
        <span>Source</span>
        <select
          className="input-dense"
          value={values.source}
          onChange={(e) => onChange({ ...values, source: e.target.value })}
        >
          <option value="">All sources</option>
          {KNOWN_SOURCES.map((src) => (
            <option key={src.key} value={src.dbName}>
              {src.label}
            </option>
          ))}
        </select>
      </label>

      {showHoursOld && (
        <label className="flex items-center gap-1.5 text-xs text-[#6B7280]">
          <span>Window</span>
          <select
            className="input-dense"
            value={values.hoursOld ?? ''}
            onChange={(e) => onChange({ ...values, hoursOld: e.target.value })}
          >
            <option value="">All time</option>
            <option value="24">24h</option>
            <option value="72">3d</option>
            <option value="168">7d</option>
            <option value="720">30d</option>
          </select>
        </label>
      )}

      {showMinWeight && (
        <label className="flex items-center gap-1.5 text-xs text-[#6B7280]">
          <span>Min Edge</span>
          <input
            type="number"
            min={1}
            max={100}
            className="input-dense w-14 text-right font-mono"
            value={values.minWeight ?? 1}
            onChange={(e) =>
              onChange({ ...values, minWeight: Math.max(1, Number(e.target.value) || 1) })
            }
          />
        </label>
      )}

      {showLimit && (
        <label className="flex items-center gap-1.5 text-xs text-[#6B7280]">
          <span>Limit</span>
          <select
            className="input-dense font-mono"
            value={values.limit ?? limitOptions[0]}
            onChange={(e) => onChange({ ...values, limit: Number(e.target.value) })}
          >
            {limitOptions.map((n) => (
              <option key={n} value={n}>
                {n === 0 ? 'All' : n}
              </option>
            ))}
          </select>
        </label>
      )}

      {onReset && (
        <button
          type="button"
          onClick={onReset}
          className="ml-auto inline-flex items-center gap-1 text-xs text-[#6B7280] hover:text-[#1F2937] px-2 py-1 rounded hover:bg-[#F3F4F6] transition-colors cursor-pointer"
        >
          <RotateCcw className="w-3 h-3" />
          Reset
        </button>
      )}
    </div>
  );
}
