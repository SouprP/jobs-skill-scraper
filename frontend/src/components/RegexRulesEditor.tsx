import { useState } from 'react';
import { Plus, RotateCcw, Save, Search, Trash2 } from 'lucide-react';
import { formatSkillLabel } from '../api/client';
import { Panel } from './Panel';

interface RegexRulesEditorProps {
  regexDrafts: Record<string, string>;
  allowUnknownSkillTags: boolean;
  saving: boolean;
  onChangeDrafts: (next: Record<string, string>) => void;
  onToggleAllowUnknown: (allow: boolean) => void;
  onResetDefaults: () => void;
}

/**
 * Collapsible editor for the REGEX skill catalog rules and the allowUnknownSkillTags toggle.
 */
export function RegexRulesEditor({
  regexDrafts,
  allowUnknownSkillTags,
  saving,
  onChangeDrafts,
  onToggleAllowUnknown,
  onResetDefaults,
}: RegexRulesEditorProps) {
  const [expanded, setExpanded] = useState(false);
  const [search, setSearch] = useState('');
  const [newSkillKey, setNewSkillKey] = useState('');
  const [newSkillTerms, setNewSkillTerms] = useState('');

  /** Normalizes the new skill key to snake_case and prepends it to the draft map. */
  const handleAddSkill = () => {
    const cleanKey = newSkillKey
      .trim()
      .toLowerCase()
      .replace(/\s+/g, '_')
      .replace(/^[_-]+|[_-]+$/g, '');
    if (!cleanKey) return;
    // default the match term to the spaced key name if left blank
    const rawTerms = newSkillTerms.trim() || cleanKey.replace(/_/g, ' ');
    onChangeDrafts({ [cleanKey]: rawTerms, ...regexDrafts });
    setNewSkillKey('');
    setNewSkillTerms('');
    setExpanded(true);
  };

  const handleRemoveSkill = (key: string) => {
    const next = { ...regexDrafts };
    delete next[key];
    onChangeDrafts(next);
  };

  const allEntries = Object.entries(regexDrafts);
  const q = search.trim().toLowerCase();
  const filteredEntries = allEntries.filter(
    ([k, v]) =>
      !q ||
      k.toLowerCase().includes(q) ||
      formatSkillLabel(k).toLowerCase().includes(q) ||
      v.toLowerCase().includes(q)
  );

  return (
    <Panel
      title={`Regex Skill Rules (${allEntries.length})`}
      meta={<span>Tech &amp; Soft catalog</span>}
      collapsible
      open={expanded}
      onToggle={setExpanded}
      actions={
        <div className="flex flex-wrap items-center gap-2">
          <label
            className="inline-flex items-center gap-1.5 text-[11px] text-[#374151] cursor-pointer"
            title="When unchecked, only skills defined in these rules (and their aliases) are kept."
          >
            <input
              type="checkbox"
              checked={allowUnknownSkillTags}
              onChange={(e) => onToggleAllowUnknown(e.target.checked)}
              className="accent-[#3B82F6]"
            />
            <span>Allow unknown tags</span>
          </label>
          <button
            type="button"
            onClick={onResetDefaults}
            className="btn-secondary py-0.5 px-2 text-[11px]"
          >
            <RotateCcw className="w-3 h-3" />
            Defaults
          </button>
          {expanded && (
            <button type="submit" disabled={saving} className="btn-success py-0.5 px-2 text-[11px]">
              <Save className="w-3 h-3" />
              Save
            </button>
          )}
        </div>
      }
    >
      <div className="space-y-2.5">
        {/* add new skill row */}
        <div className="grid grid-cols-1 md:grid-cols-12 gap-1.5">
          <input
            type="text"
            value={newSkillKey}
            onChange={(e) => setNewSkillKey(e.target.value)}
            placeholder="New skill key (e.g. rust)"
            className="input-dense font-mono md:col-span-3"
          />
          <input
            type="text"
            value={newSkillTerms}
            onChange={(e) => setNewSkillTerms(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === 'Enter') {
                e.preventDefault();
                handleAddSkill();
              }
            }}
            placeholder="Match terms, comma-separated (e.g. rust, cargo, tokio)"
            className="input-dense font-mono md:col-span-7"
          />
          <button
            type="button"
            onClick={handleAddSkill}
            className="btn-primary justify-center md:col-span-2"
          >
            <Plus className="w-3.5 h-3.5" />
            Add Skill
          </button>
        </div>

        {/* filter row */}
        <div className="flex flex-wrap items-center gap-2">
          <div className="relative flex-1 min-w-[200px]">
            <Search className="w-3.5 h-3.5 text-[#6B7280] absolute left-2.5 top-1/2 -translate-y-1/2" />
            <input
              type="text"
              value={search}
              onChange={(e) => setSearch(e.target.value)}
              placeholder="Filter skills by name or match term..."
              className="input-dense w-full pl-8"
            />
          </div>
          <span className="text-[11px] font-mono text-[#6B7280]">
            {filteredEntries.length} / {allEntries.length}
          </span>
        </div>

        {/* 2-column scrollable dense grid */}
        <div className="max-h-[480px] overflow-y-auto pr-1 grid grid-cols-1 lg:grid-cols-2 gap-1.5">
          {filteredEntries.length === 0 ? (
            <div className="lg:col-span-2 py-6 text-center text-xs text-[#6B7280]">
              No regex skill rules match &ldquo;{search}&rdquo;.
            </div>
          ) : (
            filteredEntries.map(([key, termsVal]) => {
              const termCount = termsVal
                .split(',')
                .map((t) => t.trim())
                .filter(Boolean).length;
              return (
                <div
                  key={key}
                  className="rounded bg-[#F9FAFB] border border-[#E5E7EB] p-2 space-y-1.5"
                >
                  <div className="flex items-center justify-between gap-2">
                    <div className="flex items-baseline gap-1.5 min-w-0">
                      <span className="text-xs font-semibold text-[#1F2937] truncate">
                        {formatSkillLabel(key)}
                      </span>
                      <span className="text-[11px] font-mono text-[#6B7280] truncate">{key}</span>
                    </div>
                    <div className="flex items-center gap-1.5 shrink-0">
                      <span className="text-[10px] font-mono px-1.5 py-0.2 rounded bg-white border border-[#E5E7EB] text-[#6B7280]">
                        {termCount}
                      </span>
                      <button
                        type="button"
                        onClick={() => handleRemoveSkill(key)}
                        aria-label={`Remove skill rule ${key}`}
                        title={`Remove ${key}`}
                        className="p-0.5 text-[#6B7280] hover:text-[#DC2626] hover:bg-[#FEF2F2] rounded cursor-pointer"
                      >
                        <Trash2 className="w-3.5 h-3.5" />
                      </button>
                    </div>
                  </div>
                  <input
                    type="text"
                    value={termsVal}
                    onChange={(e) => onChangeDrafts({ ...regexDrafts, [key]: e.target.value })}
                    placeholder="Comma-separated match terms..."
                    className="input-dense w-full font-mono"
                  />
                </div>
              );
            })
          )}
        </div>
      </div>
    </Panel>
  );
}
