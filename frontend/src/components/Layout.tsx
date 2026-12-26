import type { ReactNode } from 'react';
import {
  Activity,
  Briefcase,
  Clock,
  Download,
  LayoutDashboard,
  Network,
  RefreshCw,
  SlidersHorizontal,
} from 'lucide-react';
import { summarizeSourceModes } from '../api/client';
import type { PageId, ScraperStatusResponse } from '../api/types';
import { useCountdown } from './useCountdown';

interface LayoutProps {
  activePage: PageId;
  onNavigate: (page: PageId) => void;
  status: ScraperStatusResponse | null;
  statusError: string | null;
  onRefreshStatus: () => void;
  children: ReactNode;
}

const NAV_ITEMS: { id: PageId; label: string; icon: typeof LayoutDashboard }[] = [
  { id: 'overview', label: 'Overview', icon: LayoutDashboard },
  { id: 'graph', label: 'Skill Graph', icon: Network },
  { id: 'jobs', label: 'Jobs Explorer', icon: Briefcase },
  { id: 'scraper', label: 'Scraper & Config', icon: SlidersHorizontal },
  { id: 'export', label: 'Data Export', icon: Download },
];

/** Persistent shell with a sticky navigation/telemetry sidebar and an offline alert banner. */
export function Layout({
  activePage,
  onNavigate,
  status,
  statusError,
  onRefreshStatus,
  children,
}: LayoutProps) {
  const nextScrapeLabel = useCountdown(status?.autoScheduleEnabled, status?.nextScheduledScrapeAt);
  const modeSummary = status
    ? summarizeSourceModes(status.sourceModes, status.activeProxyMode)
    : null;

  return (
    <div className="min-h-screen flex flex-col lg:flex-row bg-[#F3F4F6] text-[#1F2937]">
      {/* compact sticky sidebar */}
      <aside className="lg:sticky lg:top-0 lg:h-screen lg:overflow-y-auto lg:w-52 lg:shrink-0 border-b lg:border-b-0 lg:border-r border-[#E5E7EB] bg-white flex flex-col">
        <div className="px-3 py-2.5 border-b border-[#E5E7EB] flex items-center gap-2">
          <div className="w-6 h-6 rounded bg-[#EFF6FF] border border-[#BFDBFE] flex items-center justify-center text-[#1D4ED8] shrink-0">
            <Network className="w-3.5 h-3.5" />
          </div>
          <div className="min-w-0">
            <h1 className="text-[13px] font-bold tracking-tight text-[#1F2937] leading-tight truncate">
              Skill Scraper
            </h1>
            <p className="text-[11px] text-[#6B7280] leading-tight truncate">
              Poland IT
            </p>
          </div>
        </div>

        <nav aria-label="Main navigation" className="p-1.5 flex lg:flex-col gap-0.5 overflow-x-auto">
          {NAV_ITEMS.map((item) => {
            const Icon = item.icon;
            const active = activePage === item.id;
            return (
              <button
                key={item.id}
                type="button"
                onClick={() => onNavigate(item.id)}
                aria-current={active ? 'page' : undefined}
                className={`flex items-center gap-2 px-2.5 py-1.5 rounded text-[13px] whitespace-nowrap transition-colors cursor-pointer border-l-2 ${
                  active
                    ? 'border-[#3B82F6] bg-[#EFF6FF] text-[#1D4ED8] font-semibold'
                    : 'border-transparent text-[#4B5563] hover:text-[#1F2937] hover:bg-[#F3F4F6] font-medium'
                }`}
              >
                <Icon className="w-3.5 h-3.5 shrink-0" />
                <span>{item.label}</span>
              </button>
            );
          })}
        </nav>

        {/* live scraper & queue telemetry block */}
        <div className="hidden lg:block mt-auto p-2 border-t border-[#E5E7EB]">
          <div className="rounded bg-[#F9FAFB] border border-[#E5E7EB] p-2 space-y-1.5">
            <div className="flex items-center justify-between gap-1">
              <div className="flex items-center gap-1.5 text-[11px] font-semibold min-w-0">
                <span
                  className={`w-2 h-2 rounded-full shrink-0 ${
                    statusError
                      ? 'bg-[#EF4444]'
                      : status?.running
                      ? 'bg-[#10B981] animate-pulse'
                      : status?.extracting || (status?.extractionQueueSize ?? 0) > 0
                      ? 'bg-[#3B82F6] animate-pulse'
                      : 'bg-[#9CA3AF]'
                  }`}
                />
                <span
                  className={`truncate ${
                    statusError
                      ? 'delta-down'
                      : status?.running
                      ? 'delta-up'
                      : status?.extracting
                      ? 'text-[#1D4ED8]'
                      : 'text-[#1F2937]'
                  }`}
                >
                  {statusError
                    ? 'Backend Offline'
                    : status?.running
                    ? 'Scraping Active'
                    : status?.extracting || (status?.extractionQueueSize ?? 0) > 0
                    ? `Extracting (${status?.extractionQueueSize ?? 0})`
                    : 'Idle'}
                </span>
              </div>
              <button
                type="button"
                onClick={onRefreshStatus}
                aria-label="Refresh backend status"
                title="Refresh backend status"
                className="p-0.5 text-[#6B7280] hover:text-[#1F2937] rounded hover:bg-[#E5E7EB]/70 cursor-pointer"
              >
                <RefreshCw
                  className={`w-3 h-3 ${
                    status?.running || status?.extracting ? 'animate-spin' : ''
                  }`}
                />
              </button>
            </div>

            {status && !statusError ? (
              <dl className="text-[11px] space-y-0.5">
                {status.extracting && status.currentExtractingJob && (
                  <div
                    className="text-[10px] text-[#1D4ED8] font-mono truncate pb-1 mb-1 border-b border-[#E5E7EB]"
                    title={status.currentExtractingJob}
                  >
                    {status.currentExtractingJob}
                  </div>
                )}
                <div className="flex justify-between gap-2" title={modeSummary?.detail}>
                  <dt className="text-[#6B7280]">Routing</dt>
                  <dd className="font-mono font-medium text-[#1F2937]">
                    {modeSummary?.label ?? '—'}
                  </dd>
                </div>
                <div className="flex justify-between gap-2">
                  <dt className="text-[#6B7280]">Extractor</dt>
                  <dd className="font-mono font-medium text-[#1F2937]">{status.extractorMode}</dd>
                </div>
                <div className="flex justify-between gap-2">
                  <dt className="text-[#6B7280]">Queue / Done</dt>
                  <dd className="font-mono font-medium text-[#1F2937]">
                    {status.extractionQueueSize} / {status.extractedInSession}
                  </dd>
                </div>
                <div className="flex justify-between gap-2">
                  <dt className="text-[#6B7280]">Proxies</dt>
                  <dd className="font-mono font-medium text-[#1F2937]">
                    {status.availableProxies}
                  </dd>
                </div>
                <div className="flex justify-between items-center gap-2 pt-1 border-t border-[#E5E7EB]">
                  <dt className="text-[#6B7280] inline-flex items-center gap-1">
                    <Clock className="w-3 h-3 text-[#3B82F6]" />
                    Next
                  </dt>
                  <dd className="font-mono font-medium text-[#1D4ED8]">{nextScrapeLabel}</dd>
                </div>
              </dl>
            ) : (
              <p className="text-[11px] delta-down leading-snug">
                Start Spring Boot on <code className="font-mono">:8080</code>.
              </p>
            )}
          </div>
        </div>
      </aside>

      {/* main workspace */}
      <main className="flex-1 min-w-0 flex flex-col">
        {statusError && (
          <div
            role="alert"
            className="bg-[#FEF2F2] border-b border-[#FECACA] px-4 py-1.5 flex items-center justify-between gap-3 text-xs text-[#991B1B]"
          >
            <div className="flex items-center gap-2 min-w-0">
              <Activity className="w-3.5 h-3.5 text-[#DC2626] shrink-0" />
              <span className="truncate">
                Backend unreachable at <code className="font-mono">/api</code> ({statusError}).
                Verify Spring Boot is running on port 8080.
              </span>
            </div>
            <button
              type="button"
              onClick={onRefreshStatus}
              className="px-2 py-0.5 rounded bg-white border border-[#FCA5A5] hover:bg-[#FEE2E2] text-[#991B1B] font-semibold shrink-0 cursor-pointer"
            >
              Retry
            </button>
          </div>
        )}
        <div className="flex-1 p-2.5 lg:p-3.5 max-w-[1600px] w-full mx-auto">{children}</div>
      </main>
    </div>
  );
}
