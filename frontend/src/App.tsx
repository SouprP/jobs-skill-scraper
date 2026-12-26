import { useCallback, useEffect, useState } from 'react';
import { api } from './api/client';
import type { PageId, ScraperStatusResponse } from './api/types';
import { Layout } from './components/Layout';
import { ExportPage } from './pages/ExportPage';
import { JobsPage } from './pages/JobsPage';
import { OverviewPage } from './pages/OverviewPage';
import { ScraperPage } from './pages/ScraperPage';
import { SkillGraphPage } from './pages/SkillGraphPage';

const VALID_PAGES = new Set<PageId>(['overview', 'graph', 'jobs', 'scraper', 'export']);

/** Parses the active tab from window.location.hash, defaulting to overview. */
function readPageFromHash(): PageId {
  const raw = window.location.hash.replace(/^#\/?/, '').trim().toLowerCase() as PageId;
  return VALID_PAGES.has(raw) ? raw : 'overview';
}

/** Root application shell owning hash navigation, live scraper status polling, and cross-page drilldowns. */
export default function App() {
  const [activePage, setActivePage] = useState<PageId>(readPageFromHash);
  const [status, setStatus] = useState<ScraperStatusResponse | null>(null);
  const [statusError, setStatusError] = useState<string | null>(null);

  // one-shot drilldown filters passed when jumping from overview/graph into another page
  const [graphFocusSkill, setGraphFocusSkill] = useState<string | null>(null);
  const [jobsSkillFilter, setJobsSkillFilter] = useState<string>('');

  /** Updates the active page and keeps the URL hash in sync for browser back/forward. */
  const navigate = useCallback((page: PageId) => {
    setActivePage(page);
    const targetHash = `#${page}`;
    if (window.location.hash !== targetHash) {
      window.location.hash = targetHash;
    }
  }, []);

  useEffect(() => {
    const onHashChange = () => setActivePage(readPageFromHash());
    window.addEventListener('hashchange', onHashChange);
    return () => window.removeEventListener('hashchange', onHashChange);
  }, []);

  const fetchStatus = useCallback(async () => {
    try {
      const next = await api.getScraperStatus();
      setStatus(next);
      setStatusError(null);
    } catch (err) {
      setStatusError(err instanceof Error ? err.message : 'Connection failed');
    }
  }, []);

  useEffect(() => {
    void fetchStatus();
  }, [fetchStatus]);

  // poll every 2.5s while scraping or draining the redis queue, otherwise back off to 30s
  useEffect(() => {
    const busy =
      status?.running || status?.extracting || (status?.extractionQueueSize ?? 0) > 0;
    const intervalMs = busy ? 2_500 : 30_000;
    const id = window.setInterval(() => {
      void fetchStatus();
    }, intervalMs);
    return () => window.clearInterval(id);
  }, [fetchStatus, status?.running, status?.extracting, status?.extractionQueueSize]);

  const handleInspectSkillInGraph = (skillId: string) => {
    setGraphFocusSkill(skillId);
    navigate('graph');
  };

  const handleViewJobsForSkill = (skillId: string) => {
    setJobsSkillFilter(skillId);
    navigate('jobs');
  };

  return (
    <Layout
      activePage={activePage}
      onNavigate={navigate}
      status={status}
      statusError={statusError}
      onRefreshStatus={() => void fetchStatus()}
    >
      {activePage === 'overview' && (
        <OverviewPage
          status={status}
          onRefreshStatus={() => void fetchStatus()}
          onNavigate={navigate}
          onInspectSkillInGraph={handleInspectSkillInGraph}
          onViewJobsForSkill={handleViewJobsForSkill}
        />
      )}
      {activePage === 'graph' && (
        <SkillGraphPage
          initialSkillId={graphFocusSkill}
          onClearInitialSkill={() => setGraphFocusSkill(null)}
          onViewJobsForSkill={handleViewJobsForSkill}
        />
      )}
      {activePage === 'jobs' && (
        <JobsPage
          initialSkillFilter={jobsSkillFilter}
          onClearInitialSkill={() => setJobsSkillFilter('')}
        />
      )}
      {activePage === 'scraper' && (
        <ScraperPage status={status} onRefreshStatus={() => void fetchStatus()} />
      )}
      {activePage === 'export' && <ExportPage />}
    </Layout>
  );
}
