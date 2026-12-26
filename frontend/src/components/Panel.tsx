import { useState, type ReactNode } from 'react';
import { ChevronDown, ChevronRight } from 'lucide-react';

interface PanelProps {
  title: string;
  meta?: ReactNode;
  actions?: ReactNode;
  collapsible?: boolean;
  defaultOpen?: boolean;
  open?: boolean;
  onToggle?: (nextOpen: boolean) => void;
  noBodyPadding?: boolean;
  className?: string;
  children: ReactNode;
}

/**
 * Reusable card container with a consistent panel header and optional controlled/uncontrolled collapse.
 */
export function Panel({
  title,
  meta,
  actions,
  collapsible = false,
  defaultOpen = true,
  open: controlledOpen,
  onToggle,
  noBodyPadding = false,
  className = '',
  children,
}: PanelProps) {
  const [internalOpen, setInternalOpen] = useState(defaultOpen);
  // allow parent to control open state while still working standalone
  const isOpen = controlledOpen !== undefined ? controlledOpen : internalOpen;

  const handleToggle = () => {
    const next = !isOpen;
    if (controlledOpen === undefined) {
      setInternalOpen(next);
    }
    onToggle?.(next);
  };

  return (
    <section className={`card p-0 overflow-hidden ${className}`}>
      <header className="panel-header px-3 py-1.5 border-b border-[#E5E7EB] bg-[#F9FAFB]">
        <h3>{title}</h3>
        {meta && <div className="text-[11px] text-[#6B7280] flex items-center gap-2">{meta}</div>}
        {actions && <div className="flex items-center gap-1.5">{actions}</div>}
        {collapsible && (
          <button
            type="button"
            onClick={handleToggle}
            aria-expanded={isOpen}
            aria-label={`${isOpen ? 'Collapse' : 'Expand'} ${title}`}
            className="p-0.5 rounded text-[#6B7280] hover:text-[#1F2937] hover:bg-[#E5E7EB]/70 cursor-pointer"
          >
            {isOpen ? (
              <ChevronDown className="w-3.5 h-3.5" />
            ) : (
              <ChevronRight className="w-3.5 h-3.5" />
            )}
          </button>
        )}
      </header>
      {isOpen && <div className={noBodyPadding ? '' : 'p-2.5'}>{children}</div>}
    </section>
  );
}
