import { useState } from 'react';
import { Briefcase, Download, FileJson, FileSpreadsheet, GitFork, Layers } from 'lucide-react';
import { api } from '../api/client';
import { FilterBar, type FilterValues } from '../components/FilterBar';
import { Panel } from '../components/Panel';

/**
 * Filtered dataset export view generating direct CSV/JSON download links against /api/export/*.
 */
export function ExportPage() {
  const [filters, setFilters] = useState<FilterValues>({
    seniority: '',
    source: '',
    hoursOld: '',
    minWeight: 1,
  });
  const [skillFilter, setSkillFilter] = useState('');

  const hoursOld = filters.hoursOld ? Number(filters.hoursOld) : undefined;
  const minWeight = filters.minWeight ?? 1;
  const common = {
    seniority: filters.seniority || undefined,
    source: filters.source || undefined,
    hoursOld,
  };

  // build export download links reactively from the active filter state
  const datasets = [
    {
      title: 'Jobs Dataset',
      scope: 'Filtered jobs + skills',
      description:
        'Job nodes with company, location, seniority, source, URL, timestamps, and required skills (honors optional skill filter).',
      icon: Briefcase,
      csvUrl: api.exportUrls.jobs({
        format: 'csv',
        skill: skillFilter.trim() || undefined,
        ...common,
      }),
      jsonUrl: api.exportUrls.jobs({
        format: 'json',
        skill: skillFilter.trim() || undefined,
        ...common,
      }),
    },
    {
      title: 'Skills Ranking',
      scope: 'Demand counts',
      description: 'Normalized skills sorted by job demand count for the active filters.',
      icon: Layers,
      csvUrl: api.exportUrls.skills({ format: 'csv', ...common }),
      jsonUrl: api.exportUrls.skills({ format: 'json', ...common }),
    },
    {
      title: 'Skill Links',
      scope: `Links ≥ ${minWeight}`,
      description:
        'Linked skill pairs and how many jobs mention both (source, target, weight).',
      icon: GitFork,
      csvUrl: api.exportUrls.cooccurrences({ format: 'csv', minWeight, ...common }),
      jsonUrl: api.exportUrls.cooccurrences({ format: 'json', minWeight, ...common }),
    },
    {
      title: 'Full Graph Snapshot',
      scope: 'Combined bundle',
      description:
        'Single JSON snapshot combining filtered skills, skill links, jobs, and export metadata from the same time window.',
      icon: FileJson,
      csvUrl: null,
      jsonUrl: api.exportUrls.snapshot({ minWeight, ...common }),
    },
  ];

  return (
    <div className="space-y-2.5">
      <div className="flex flex-wrap items-baseline gap-2.5">
        <h2 className="text-base font-bold text-[#1F2937]">Data Export</h2>
        <span className="text-xs text-[#6B7280]">
          Download CSV or JSON datasets
        </span>
      </div>

      <FilterBar
        values={filters}
        onChange={setFilters}
        showHoursOld
        showMinWeight
        onReset={() => {
          setFilters({ seniority: '', source: '', hoursOld: '', minWeight: 1 });
          setSkillFilter('');
        }}
      />

      <div className="card py-1.5 px-2.5 flex flex-wrap items-center gap-2 text-xs">
        <span className="text-[#6B7280]">Jobs skill filter (optional):</span>
        <input
          type="text"
          value={skillFilter}
          onChange={(e) => setSkillFilter(e.target.value)}
          placeholder="Comma-separated skills (e.g. java, spring_boot, docker)"
          className="input-dense flex-1 min-w-[220px] max-w-md font-mono"
        />
      </div>

      <Panel title="Available Datasets" meta={<span>4 export formats</span>} noBodyPadding>
        <div className="overflow-x-auto">
          <table className="table">
            <thead>
              <tr>
                <th>Dataset</th>
                <th className="text-left">Scope</th>
                <th className="text-left">Description</th>
                <th>Download</th>
              </tr>
            </thead>
            <tbody>
              {datasets.map((ds) => {
                const Icon = ds.icon;
                return (
                  <tr key={ds.title}>
                    <td className="whitespace-nowrap">
                      <div className="inline-flex items-center gap-2 font-semibold text-[#1F2937]">
                        <Icon className="w-3.5 h-3.5 text-[#3B82F6] shrink-0" />
                        <span>{ds.title}</span>
                      </div>
                    </td>
                    <td className="text-left whitespace-nowrap font-mono text-[11px] text-[#6B7280]">
                      {ds.scope}
                    </td>
                    <td className="text-left text-[#4B5563] max-w-lg">{ds.description}</td>
                    <td className="whitespace-nowrap">
                      <div className="inline-flex items-center justify-end gap-1.5">
                        {ds.csvUrl && (
                          <a href={ds.csvUrl} download className="btn-success py-1 px-2 text-[11px]">
                            <FileSpreadsheet className="w-3 h-3" />
                            CSV
                          </a>
                        )}
                        <a href={ds.jsonUrl} download className="btn-primary py-1 px-2 text-[11px]">
                          <Download className="w-3 h-3" />
                          JSON
                        </a>
                      </div>
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      </Panel>
    </div>
  );
}
