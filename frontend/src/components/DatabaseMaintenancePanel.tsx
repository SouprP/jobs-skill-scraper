import { useState } from 'react';
import { Trash2 } from 'lucide-react';
import { KNOWN_SOURCES } from '../api/types';
import { Panel } from './Panel';

interface DatabaseMaintenancePanelProps {
  disabled: boolean;
  disabledReason?: string;
  purging: boolean;
  onPurge: (options: {
    source: string | null;
    includeConfig: boolean;
    includeProxies: boolean;
  }) => Promise<void>;
}

/**
 * Collapsible danger-zone panel for purging a single job board or wiping Neo4j + Redis completely.
 */
export function DatabaseMaintenancePanel({
  disabled,
  disabledReason,
  purging,
  onPurge,
}: DatabaseMaintenancePanelProps) {
  // tracks which confirmation prompt is open (a source dbName or "__ALL__")
  const [purgeTarget, setPurgeTarget] = useState<string | null>(null);
  const [includeConfig, setIncludeConfig] = useState(false);
  const [includeProxies, setIncludeProxies] = useState(false);

  const handleConfirm = async (source: string | null) => {
    await onPurge({
      source,
      // config/proxy wipe checkboxes only apply to a full database purge
      includeConfig: source === null ? includeConfig : false,
      includeProxies: source === null ? includeProxies : false,
    });
    setPurgeTarget(null);
  };

  return (
    <Panel
      title="Database Maintenance (Neo4j & Redis)"
      meta={
        disabledReason ? (
          <span className="value-warn font-medium">{disabledReason}</span>
        ) : (
          <span className="delta-down font-medium">Destructive actions</span>
        )
      }
      collapsible
      defaultOpen={false}
      className="border-[#FECACA]"
    >
      <div className="space-y-3">
        <p className="text-xs text-[#6B7280]">
          Purge a single job board or wipe all scraped jobs, graph edges, and Redis dedup caches so
          postings can be re-scraped cleanly.
        </p>

        {/* purge by source */}
        <div className="flex flex-wrap items-center gap-2">
          <span className="text-xs text-[#4B5563] font-medium">Purge source:</span>
          {KNOWN_SOURCES.map((src) =>
            purgeTarget === src.dbName ? (
              <div
                key={src.key}
                className="inline-flex items-center gap-1.5 bg-[#FEF2F2] border border-[#FECACA] rounded px-2 py-1 text-xs"
              >
                <span className="text-[#991B1B] font-medium">Purge {src.label}?</span>
                <button
                  type="button"
                  onClick={() => void handleConfirm(src.dbName)}
                  disabled={disabled || purging}
                  className="btn-danger py-0.5 px-2 text-[11px]"
                >
                  Confirm
                </button>
                <button
                  type="button"
                  onClick={() => setPurgeTarget(null)}
                  className="btn-secondary py-0.5 px-2 text-[11px]"
                >
                  Cancel
                </button>
              </div>
            ) : (
              <button
                key={src.key}
                type="button"
                onClick={() => setPurgeTarget(src.dbName)}
                disabled={disabled || purging}
                className="btn-secondary text-[#991B1B] border-[#FECACA] hover:bg-[#FEF2F2]"
              >
                Purge {src.label}
              </button>
            )
          )}
        </div>

        {/* full database purge */}
        <div className="pt-2.5 border-t border-[#E5E7EB] flex flex-wrap items-center justify-between gap-3">
          <div className="flex flex-wrap items-center gap-4 text-xs text-[#374151]">
            <label className="inline-flex items-center gap-1.5 cursor-pointer">
              <input
                type="checkbox"
                checked={includeConfig}
                onChange={(e) => setIncludeConfig(e.target.checked)}
                className="accent-[#DC2626]"
              />
              <span>Also reset saved runtime config</span>
            </label>
            <label className="inline-flex items-center gap-1.5 cursor-pointer">
              <input
                type="checkbox"
                checked={includeProxies}
                onChange={(e) => setIncludeProxies(e.target.checked)}
                className="accent-[#DC2626]"
              />
              <span>Also clear proxy pool</span>
            </label>
          </div>

          {purgeTarget === '__ALL__' ? (
            <div className="inline-flex items-center gap-1.5 bg-[#FEF2F2] border border-[#FCA5A5] rounded px-2.5 py-1 text-xs">
              <button
                type="button"
                onClick={() => void handleConfirm(null)}
                disabled={disabled || purging}
                className="btn-danger py-0.5 px-2 text-[11px]"
              >
                {purging ? 'Purging...' : 'Confirm Full Purge'}
              </button>
              <button
                type="button"
                onClick={() => setPurgeTarget(null)}
                className="btn-secondary py-0.5 px-2 text-[11px]"
              >
                Cancel
              </button>
            </div>
          ) : (
            <button
              type="button"
              onClick={() => setPurgeTarget('__ALL__')}
              disabled={disabled || purging}
              className="btn-danger"
            >
              <Trash2 className="w-3.5 h-3.5" />
              Purge All Databases
            </button>
          )}
        </div>
      </div>
    </Panel>
  );
}
