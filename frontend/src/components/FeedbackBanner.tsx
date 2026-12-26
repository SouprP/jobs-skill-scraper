import { AlertTriangle, CheckCircle2, Info, X } from 'lucide-react';

export interface FeedbackMessage {
  type: 'ok' | 'err' | 'info';
  text: string;
}

interface FeedbackBannerProps {
  feedback: FeedbackMessage | null;
  onDismiss?: () => void;
}

const STYLES: Record<FeedbackMessage['type'], string> = {
  ok: 'bg-[#ECFDF5] border-[#A7F3D0] text-[#065F46]',
  err: 'bg-[#FEF2F2] border-[#FECACA] text-[#991B1B]',
  info: 'bg-[#EFF6FF] border-[#BFDBFE] text-[#1E40AF]',
};

/** Inline status or error banner with accessible role (alert for errors, status otherwise). */
export function FeedbackBanner({ feedback, onDismiss }: FeedbackBannerProps) {
  if (!feedback) return null;

  return (
    <div
      role={feedback.type === 'err' ? 'alert' : 'status'}
      className={`rounded px-3 py-1.5 text-xs flex items-center justify-between gap-2 border ${STYLES[feedback.type]}`}
    >
      <div className="flex items-center gap-2 min-w-0">
        {feedback.type === 'ok' ? (
          <CheckCircle2 className="w-3.5 h-3.5 text-[#047857] shrink-0" />
        ) : feedback.type === 'err' ? (
          <AlertTriangle className="w-3.5 h-3.5 text-[#DC2626] shrink-0" />
        ) : (
          <Info className="w-3.5 h-3.5 text-[#1D4ED8] shrink-0" />
        )}
        <span className="truncate sm:whitespace-normal">{feedback.text}</span>
      </div>
      {onDismiss && (
        <button
          type="button"
          onClick={onDismiss}
          aria-label="Dismiss notification"
          className="p-0.5 text-[#6B7280] hover:text-[#1F2937] rounded hover:bg-black/5 shrink-0 cursor-pointer"
        >
          <X className="w-3.5 h-3.5" />
        </button>
      )}
    </div>
  );
}
