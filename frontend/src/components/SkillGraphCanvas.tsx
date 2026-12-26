import { useEffect, useRef } from 'react';
import { Maximize2, ZoomIn, ZoomOut } from 'lucide-react';
import { formatSkillLabel } from '../api/client';
import type { SkillGraphResponse } from '../api/types';

interface SkillGraphCanvasProps {
  graph: SkillGraphResponse;
  spacing: number;
  selectedSkillId: string | null;
  onSelectSkill: (skillId: string | null) => void;
}

interface SimNode {
  id: string;
  label: string;
  jobCount: number;
  degree: number;
  radius: number;
  x: number;
  y: number;
  vx: number;
  vy: number;
  color: string;
}

interface SimEdge {
  source: SimNode;
  target: SimNode;
  weight: number;
}

const NODE_PALETTE = [
  '#3B82F6', // blue (primary accent)
  '#10B981', // emerald
  '#F59E0B', // amber
  '#6366F1', // indigo
  '#0EA5E9', // sky
  '#EF4444', // red
];

/**
 * Interactive 2D canvas force-directed graph for skill co-occurrences.
 * Supports pan, zoom, node dragging, idle sleep/wake rendering, and prefers-reduced-motion.
 */
export function SkillGraphCanvas({
  graph,
  spacing,
  selectedSkillId,
  onSelectSkill,
}: SkillGraphCanvasProps) {
  const containerRef = useRef<HTMLDivElement | null>(null);
  const canvasRef = useRef<HTMLCanvasElement | null>(null);
  const selectedRef = useRef<string | null>(selectedSkillId);
  const onSelectRef = useRef(onSelectSkill);
  const spacingRef = useRef(spacing);
  const reheatRef = useRef<() => void>(() => {});
  const wakeRef = useRef<() => void>(() => {});

  onSelectRef.current = onSelectSkill;

  useEffect(() => {
    selectedRef.current = selectedSkillId;
    wakeRef.current();
  }, [selectedSkillId]);

  useEffect(() => {
    spacingRef.current = spacing;
    reheatRef.current();
  }, [spacing]);

  const cameraRef = useRef({ x: 0, y: 0, scale: 1 });
  const zoomActionRef = useRef<(factor: number) => void>(() => {});
  const resetViewRef = useRef<() => void>(() => {});

  useEffect(() => {
    const canvas = canvasRef.current;
    const container = containerRef.current;
    if (!canvas || !container) return;

    const ctx = canvas.getContext('2d');
    if (!ctx) return;

    const prefersReducedMotion =
      typeof window !== 'undefined' &&
      window.matchMedia('(prefers-reduced-motion: reduce)').matches;

    let width = container.clientWidth || 800;
    let height = container.clientHeight || 600;
    let dpr = window.devicePixelRatio || 1;
    let rafId: number | null = null;

    const maxJobs = Math.max(...graph.nodes.map((n) => n.jobCount), 1);
    const maxWeight = Math.max(...graph.edges.map((e) => e.weight), 1);
    const initSpacing = spacingRef.current;

    // golden-angle spiral layout gives a balanced starting spread before physics runs
    const nodes: SimNode[] = graph.nodes.map((n, i) => {
      const angle = i * 2.399963;
      const dist = (60 + Math.sqrt(i + 1) * 68) * initSpacing;
      const ratio = n.jobCount / maxJobs;
      return {
        id: n.id,
        label: formatSkillLabel(n.id),
        jobCount: n.jobCount,
        degree: 0,
        radius: 7 + Math.sqrt(ratio) * 14,
        x: Math.cos(angle) * dist,
        y: Math.sin(angle) * dist,
        vx: 0,
        vy: 0,
        color: NODE_PALETTE[i % NODE_PALETTE.length],
      };
    });

    const nodeById = new Map(nodes.map((n) => [n.id, n]));
    const edges: SimEdge[] = [];
    const neighbors = new Map<string, Set<string>>();

    for (const e of graph.edges) {
      const s = nodeById.get(e.source);
      const t = nodeById.get(e.target);
      if (s && t) {
        edges.push({ source: s, target: t, weight: e.weight });
        s.degree++;
        t.degree++;
        if (!neighbors.has(s.id)) neighbors.set(s.id, new Set());
        if (!neighbors.has(t.id)) neighbors.set(t.id, new Set());
        neighbors.get(s.id)!.add(t.id);
        neighbors.get(t.id)!.add(s.id);
      }
    }

    /** Computes the bounding box of all nodes and centers/scales the camera to fit. */
    const fitToViewport = () => {
      if (nodes.length === 0) {
        cameraRef.current = { x: 0, y: 0, scale: 1 };
        return;
      }
      let minX = Infinity;
      let maxX = -Infinity;
      let minY = Infinity;
      let maxY = -Infinity;
      for (const n of nodes) {
        const pad = n.radius + 36;
        if (n.x - pad < minX) minX = n.x - pad;
        if (n.x + pad > maxX) maxX = n.x + pad;
        if (n.y - pad < minY) minY = n.y - pad;
        if (n.y + pad > maxY) maxY = n.y + pad;
      }
      const spanX = Math.max(100, maxX - minX);
      const spanY = Math.max(100, maxY - minY);
      const scale = Math.max(
        0.3,
        Math.min(1.15, Math.min((width - 48) / spanX, (height - 48) / spanY))
      );
      cameraRef.current = {
        x: -(minX + maxX) / 2,
        y: -(minY + maxY) / 2,
        scale,
      };
    };

    let alpha = 1.0;
    let userAdjustedCamera = false;
    let autoFitPending = true;
    let hoveredId: string | null = null;
    let draggedNode: SimNode | null = null;
    let isPanning = false;
    let pointerDownPos = { x: 0, y: 0 };
    let lastPanPos = { x: 0, y: 0 };
    let didMove = false;

    /** Advances one repulsion + spring-attraction physics tick and cools alpha. */
    const stepPhysics = () => {
      if (alpha < 0.004) return;
      const sp = Math.max(0.6, spacingRef.current);
      const repulsion = 14_000 * sp * sp;
      const centerPull = 0.0038 / sp;

      for (let i = 0; i < nodes.length; i++) {
        const a = nodes[i];
        a.vx -= a.x * centerPull * alpha;
        a.vy -= a.y * centerPull * alpha;

        for (let j = i + 1; j < nodes.length; j++) {
          const b = nodes[j];
          const dx = b.x - a.x || 0.01;
          const dy = b.y - a.y || 0.01;
          const distSq = dx * dx + dy * dy + 120;
          const dist = Math.sqrt(distSq);
          const minDist = a.radius + b.radius + 48 * sp;
          let force = (repulsion / distSq) * alpha;
          if (dist < minDist) {
            force += (minDist - dist) * 0.24;
          }
          const fx = (dx / dist) * force;
          const fy = (dy / dist) * force;
          a.vx -= fx;
          a.vy -= fy;
          b.vx += fx;
          b.vy += fy;
        }
      }

      for (const edge of edges) {
        const dx = edge.target.x - edge.source.x;
        const dy = edge.target.y - edge.source.y;
        const dist = Math.sqrt(dx * dx + dy * dy) || 1;
        const normWeight = edge.weight / maxWeight;
        const targetDist = (225 - normWeight * 75) * sp;
        const degreeDamp =
          1 / Math.sqrt(Math.max(1, Math.min(edge.source.degree, edge.target.degree)));
        const spring = (dist - targetDist) * (0.012 + normWeight * 0.014) * degreeDamp * alpha;
        const fx = (dx / dist) * spring;
        const fy = (dy / dist) * spring;
        edge.source.vx += fx;
        edge.source.vy += fy;
        edge.target.vx -= fx;
        edge.target.vy -= fy;
      }

      for (const n of nodes) {
        if (n === draggedNode) continue;
        n.vx *= 0.8;
        n.vy *= 0.8;
        n.x += n.vx;
        n.y += n.vy;
      }

      alpha *= 0.982;
      if (autoFitPending && alpha < 0.28) {
        fitToViewport();
        if (alpha < 0.08) {
          autoFitPending = false;
        }
      }
    };

    const draw = () => {
      ctx.save();
      ctx.scale(dpr, dpr);
      ctx.clearRect(0, 0, width, height);

      const cam = cameraRef.current;
      ctx.translate(width / 2, height / 2);
      ctx.scale(cam.scale, cam.scale);
      ctx.translate(cam.x, cam.y);

      const focusId = hoveredId ?? selectedRef.current;
      const focusNeighbors = focusId ? neighbors.get(focusId) : null;

      // draw edges
      for (const edge of edges) {
        const isConnected =
          focusId !== null && (edge.source.id === focusId || edge.target.id === focusId);
        const dimmed = focusId !== null && !isConnected;
        const norm = edge.weight / maxWeight;

        ctx.beginPath();
        ctx.moveTo(edge.source.x, edge.source.y);
        ctx.lineTo(edge.target.x, edge.target.y);
        ctx.lineWidth = (isConnected ? 1.75 : 0.75) + norm * (isConnected ? 2.5 : 1.75);
        ctx.strokeStyle = isConnected
          ? 'rgba(59, 130, 246, 0.88)'
          : dimmed
          ? 'rgba(209, 213, 219, 0.35)'
          : `rgba(107, 114, 128, ${0.18 + norm * 0.28})`;
        ctx.stroke();

        if (isConnected) {
          const mx = (edge.source.x + edge.target.x) / 2;
          const my = (edge.source.y + edge.target.y) / 2;
          ctx.font = '600 10px ui-monospace, monospace';
          ctx.textAlign = 'center';
          ctx.textBaseline = 'middle';
          const text = String(edge.weight);
          const tw = ctx.measureText(text).width + 8;
          ctx.fillStyle = '#EFF6FF';
          ctx.fillRect(mx - tw / 2, my - 7, tw, 14);
          ctx.strokeStyle = '#BFDBFE';
          ctx.lineWidth = 1;
          ctx.strokeRect(mx - tw / 2, my - 7, tw, 14);
          ctx.fillStyle = '#1D4ED8';
          ctx.fillText(text, mx, my);
        }
      }

      // draw nodes
      for (const n of nodes) {
        const isSelected = n.id === selectedRef.current;
        const isHovered = n.id === hoveredId;
        const isNeighbor = focusNeighbors?.has(n.id) ?? false;
        const dimmed = focusId !== null && n.id !== focusId && !isNeighbor;

        ctx.beginPath();
        ctx.arc(n.x, n.y, n.radius, 0, Math.PI * 2);
        ctx.fillStyle = dimmed ? '#E5E7EB' : n.color;
        ctx.fill();

        if (isSelected || isHovered) {
          ctx.lineWidth = 2.5;
          ctx.strokeStyle = '#1F2937';
          ctx.stroke();
        } else {
          ctx.lineWidth = 1.5;
          ctx.strokeStyle = '#FFFFFF';
          ctx.stroke();
        }
      }

      // draw crisp light-mode labels
      for (const n of nodes) {
        const isSelected = n.id === selectedRef.current;
        const isHovered = n.id === hoveredId;
        const isNeighbor = focusNeighbors?.has(n.id) ?? false;
        const dimmed = focusId !== null && n.id !== focusId && !isNeighbor;
        if (dimmed) continue;

        const showLabel =
          isSelected || isHovered || isNeighbor || n.radius >= 9.5 || cam.scale >= 0.72;
        if (!showLabel) continue;

        ctx.font = `${isSelected || isHovered ? '600' : '500'} 11px Inter, system-ui, sans-serif`;
        ctx.textAlign = 'center';
        ctx.textBaseline = 'top';
        const labelY = n.y + n.radius + 4;
        const tw = ctx.measureText(n.label).width + 8;

        ctx.fillStyle = 'rgba(255, 255, 255, 0.92)';
        ctx.fillRect(n.x - tw / 2, labelY - 1, tw, 15);
        ctx.strokeStyle = isSelected || isHovered ? '#3B82F6' : '#E5E7EB';
        ctx.lineWidth = 0.8;
        ctx.strokeRect(n.x - tw / 2, labelY - 1, tw, 15);
        ctx.fillStyle = isSelected || isHovered ? '#1D4ED8' : '#1F2937';
        ctx.fillText(n.label, n.x, labelY + 1);
      }

      ctx.restore();
    };

    const renderFrame = () => {
      rafId = null;
      stepPhysics();
      draw();
      // stop scheduling frames once physics settles so idle tabs use zero cpu
      if (!prefersReducedMotion && (alpha >= 0.004 || draggedNode !== null || isPanning)) {
        scheduleFrame();
      }
    };

    const scheduleFrame = () => {
      if (rafId === null) {
        rafId = requestAnimationFrame(renderFrame);
      }
    };

    const resize = () => {
      width = container.clientWidth || 800;
      height = container.clientHeight || 600;
      dpr = window.devicePixelRatio || 1;
      canvas.width = Math.floor(width * dpr);
      canvas.height = Math.floor(height * dpr);
      canvas.style.width = `${width}px`;
      canvas.style.height = `${height}px`;
      scheduleFrame();
    };
    resize();

    const resizeObserver = new ResizeObserver(resize);
    resizeObserver.observe(container);

    reheatRef.current = () => {
      alpha = 0.75;
      autoFitPending = !userAdjustedCamera;
      if (prefersReducedMotion) {
        for (let k = 0; k < 120; k++) stepPhysics();
        alpha = 0;
        if (!userAdjustedCamera) fitToViewport();
      }
      scheduleFrame();
    };

    wakeRef.current = scheduleFrame;

    const screenToWorld = (sx: number, sy: number) => {
      const cam = cameraRef.current;
      return {
        x: (sx - width / 2) / cam.scale - cam.x,
        y: (sy - height / 2) / cam.scale - cam.y,
      };
    };

    const hitTest = (sx: number, sy: number): SimNode | null => {
      const { x, y } = screenToWorld(sx, sy);
      for (let i = nodes.length - 1; i >= 0; i--) {
        const n = nodes[i];
        const dx = x - n.x;
        const dy = y - n.y;
        const r = n.radius + 5 / cameraRef.current.scale;
        if (dx * dx + dy * dy <= r * r) {
          return n;
        }
      }
      return null;
    };

    zoomActionRef.current = (factor: number) => {
      userAdjustedCamera = true;
      const cam = cameraRef.current;
      cam.scale = Math.max(0.2, Math.min(3.5, cam.scale * factor));
      scheduleFrame();
    };

    resetViewRef.current = () => {
      userAdjustedCamera = false;
      fitToViewport();
      scheduleFrame();
    };

    const getCanvasPos = (e: MouseEvent | WheelEvent) => {
      const rect = canvas.getBoundingClientRect();
      return { x: e.clientX - rect.left, y: e.clientY - rect.top };
    };

    const onMouseDown = (e: MouseEvent) => {
      const pos = getCanvasPos(e);
      pointerDownPos = pos;
      lastPanPos = pos;
      didMove = false;
      const hit = hitTest(pos.x, pos.y);
      if (hit) {
        draggedNode = hit;
        if (!prefersReducedMotion) alpha = Math.max(alpha, 0.35);
      } else {
        isPanning = true;
      }
      scheduleFrame();
    };

    const onMouseMove = (e: MouseEvent) => {
      const pos = getCanvasPos(e);
      if (Math.hypot(pos.x - pointerDownPos.x, pos.y - pointerDownPos.y) > 4) {
        didMove = true;
      }
      if (draggedNode) {
        const world = screenToWorld(pos.x, pos.y);
        draggedNode.x = world.x;
        draggedNode.y = world.y;
        draggedNode.vx = 0;
        draggedNode.vy = 0;
        if (!prefersReducedMotion) alpha = Math.max(alpha, 0.22);
        canvas.style.cursor = 'grabbing';
        scheduleFrame();
        return;
      }
      if (isPanning) {
        userAdjustedCamera = true;
        const cam = cameraRef.current;
        cam.x += (pos.x - lastPanPos.x) / cam.scale;
        cam.y += (pos.y - lastPanPos.y) / cam.scale;
        lastPanPos = pos;
        canvas.style.cursor = 'grabbing';
        scheduleFrame();
        return;
      }
      const hit = hitTest(pos.x, pos.y);
      const nextHoveredId = hit ? hit.id : null;
      if (nextHoveredId !== hoveredId) {
        hoveredId = nextHoveredId;
        canvas.style.cursor = hit ? 'pointer' : 'grab';
        scheduleFrame();
      }
    };

    const onMouseUp = (e: MouseEvent) => {
      if (!didMove) {
        const pos = getCanvasPos(e);
        const hit = hitTest(pos.x, pos.y);
        onSelectRef.current(hit ? hit.id : null);
      }
      draggedNode = null;
      isPanning = false;
      canvas.style.cursor = hoveredId ? 'pointer' : 'grab';
      scheduleFrame();
    };

    const onWheel = (e: WheelEvent) => {
      e.preventDefault();
      userAdjustedCamera = true;
      const pos = getCanvasPos(e);
      const before = screenToWorld(pos.x, pos.y);
      const factor = e.deltaY < 0 ? 1.12 : 0.89;
      const cam = cameraRef.current;
      cam.scale = Math.max(0.2, Math.min(3.5, cam.scale * factor));
      const after = screenToWorld(pos.x, pos.y);
      cam.x += after.x - before.x;
      cam.y += after.y - before.y;
      scheduleFrame();
    };

    canvas.addEventListener('mousedown', onMouseDown);
    window.addEventListener('mousemove', onMouseMove);
    window.addEventListener('mouseup', onMouseUp);
    canvas.addEventListener('wheel', onWheel, { passive: false });

    // prewarm physics synchronously so the initial frame opens already untangled
    const prewarmTicks = prefersReducedMotion ? 160 : 110;
    for (let k = 0; k < prewarmTicks; k++) {
      stepPhysics();
    }
    if (prefersReducedMotion) {
      alpha = 0;
    }
    fitToViewport();
    scheduleFrame();

    return () => {
      if (rafId !== null) cancelAnimationFrame(rafId);
      resizeObserver.disconnect();
      canvas.removeEventListener('mousedown', onMouseDown);
      window.removeEventListener('mousemove', onMouseMove);
      window.removeEventListener('mouseup', onMouseUp);
      canvas.removeEventListener('wheel', onWheel);
    };
  }, [graph]);

  return (
    <div
      ref={containerRef}
      className="relative w-full h-[600px] bg-white overflow-hidden select-none"
    >
      {graph.nodes.length === 0 ? (
        <div className="h-full flex items-center justify-center text-xs text-[#6B7280]">
          No skill graph nodes match the current filters.
        </div>
      ) : (
        <canvas ref={canvasRef} className="block w-full h-full" />
      )}

      {/* compact floating controls */}
      <div className="absolute bottom-2.5 right-2.5 flex items-center gap-0.5 bg-white/95 border border-[#D1D5DB] rounded p-0.5 shadow-xs">
        <button
          type="button"
          onClick={() => zoomActionRef.current(1.2)}
          aria-label="Zoom in"
          title="Zoom in"
          className="p-1.5 text-[#4B5563] hover:text-[#1F2937] hover:bg-[#F3F4F6] rounded cursor-pointer"
        >
          <ZoomIn className="w-3.5 h-3.5" />
        </button>
        <button
          type="button"
          onClick={() => zoomActionRef.current(0.82)}
          aria-label="Zoom out"
          title="Zoom out"
          className="p-1.5 text-[#4B5563] hover:text-[#1F2937] hover:bg-[#F3F4F6] rounded cursor-pointer"
        >
          <ZoomOut className="w-3.5 h-3.5" />
        </button>
        <button
          type="button"
          onClick={() => resetViewRef.current()}
          aria-label="Fit graph to view"
          title="Fit graph to view"
          className="p-1.5 text-[#4B5563] hover:text-[#1F2937] hover:bg-[#F3F4F6] rounded cursor-pointer"
        >
          <Maximize2 className="w-3.5 h-3.5" />
        </button>
      </div>

      <div className="absolute top-2.5 left-2.5 text-[11px] text-[#6B7280] bg-white/90 border border-[#E5E7EB] rounded px-2 py-0.5">
        Drag nodes · Scroll zoom · Click node to inspect
      </div>
    </div>
  );
}
