import { memo, useMemo, useState } from 'react';
import {
  Background, Controls, Handle, Position, ReactFlow, type Edge, type Node, type NodeProps, type NodeTypes
} from '@xyflow/react';
import { CircleAlert, FileText, CreditCard, Undo2, Landmark, Activity } from 'lucide-react';
import '@xyflow/react/dist/style.css';
import type { EvidenceGraph, EvidenceNode } from './studioApi';
import { label, money } from './studioState';

const icons = { ORDER: FileText, PAYMENT: CreditCard, REFUND: Undo2, SETTLEMENT: Landmark, EXCEPTION: CircleAlert };
const lanes: Record<string, number> = { ORDER: 0, PAYMENT: 1, REFUND: 2, SETTLEMENT: 2, EXCEPTION: 0, EVENT: 3 };

type FinancialNode = Node<{
  evidence: EvidenceNode;
  future: boolean;
  select: (id: string) => void;
}, 'financial'>;

const TransactionNode = memo(function TransactionNode({ data, selected }: NodeProps<FinancialNode>) {
  const { evidence, future, select } = data;
  const Icon = icons[evidence.type as keyof typeof icons] ?? Activity;
  return (
    <div className={future && !selected ? 'lp-graph-node lp-future' : 'lp-graph-node'}>
      <Handle type="target" position={Position.Left} isConnectable={false} />
      <button type="button" className="lp-node-button nodrag nopan" aria-pressed={selected}
        aria-label={label(evidence.type) + ' ' + evidence.label}
        data-evidence-id={evidence.evidenceId} onClick={event => {
          event.stopPropagation();
          select(evidence.evidenceId);
        }}>
        <span><Icon size={13} aria-hidden="true" /> {label(evidence.type)}</span>
        <strong title={evidence.label}>{evidence.label}</strong>
        {evidence.amount !== null && <small>{money(evidence.amount, evidence.currency)}</small>}
      </button>
      <Handle type="source" position={Position.Right} isConnectable={false} />
    </div>
  );
});

const nodeTypes = { financial: TransactionNode } satisfies NodeTypes;

function layout(graph: EvidenceGraph, selected: string | null, future: Set<string>, select: (id: string) => void) {
  const rows = new Map<number, number>();
  const positions = new Map<string, { x: number; y: number }>();
  for (const evidence of graph.nodes) {
    const lane = lanes[evidence.type] ?? 3;
    const row = rows.get(lane) ?? 0;
    rows.set(lane, row + 1);
    positions.set(evidence.id, { x: lane * 215, y: row * 112 });
  }
  // Vertically center each lane. The order within a lane is the server's evidence order.
  const tallest = Math.max(0, ...rows.values());
  const nodes: FinancialNode[] = graph.nodes.map(evidence => {
    const point = positions.get(evidence.id)!;
    const offset = (tallest - (rows.get(point.x / 215) ?? 0)) * 56;
    return {
      id: evidence.id, type: 'financial', position: { x: point.x, y: point.y + offset },
      selected: evidence.evidenceId === selected, selectable: false, focusable: false,
      data: { evidence, future: future.has(evidence.evidenceId), select }
    };
  });
  const ids = new Map(graph.nodes.map(node => [node.id, node.evidenceId]));
  const edges: Edge[] = graph.edges.filter(edge => ids.has(edge.source) && ids.has(edge.target)).map(edge => {
    const highlighted = ids.get(edge.source) === selected || ids.get(edge.target) === selected;
    const quiet = edge.type === 'EXCEPTION_EVIDENCE' || edge.type === 'CASE_CONTEXT';
    return {
      id: edge.id, source: edge.source, target: edge.target, type: 'smoothstep', selectable: false,
      className: [highlighted && 'lp-edge-active', quiet && 'lp-edge-context'].filter(Boolean).join(' '),
      ariaLabel: label(edge.type)
    };
  });
  return { nodes, edges };
}

export default function EvidenceCanvas({ graph, selected, future, onSelect }: {
  graph: EvidenceGraph;
  selected: string | null;
  future: Set<string>;
  onSelect: (id: string) => void;
}) {
  const [showMobileGraph, setShowMobileGraph] = useState(false);
  const { nodes, edges } = useMemo(() => layout(graph, selected, future, onSelect), [graph, selected, future, onSelect]);
  return (
    <section className="lp-canvas-section" aria-labelledby="canvas-title">
      <div className="lp-section-heading">
        <h2 id="canvas-title">Transaction canvas</h2>
        <button className="lp-mobile-canvas-toggle" type="button" aria-expanded={showMobileGraph}
          onClick={() => setShowMobileGraph(value => !value)}>{showMobileGraph ? 'Hide graph' : 'Show graph'}</button>
      </div>
      <div className={'lp-canvas' + (showMobileGraph ? ' lp-canvas-mobile-visible' : '')}>
        <ReactFlow nodes={nodes} edges={edges} nodeTypes={nodeTypes} fitView fitViewOptions={{ padding: .13, maxZoom: 1.25 }}
          minZoom={.1} maxZoom={2.25} nodesDraggable={false} nodesConnectable={false}
          onNodeClick={(_, node) => onSelect(node.data.evidence.evidenceId)}
          deleteKeyCode={null} elementsSelectable={false} attributionPosition="bottom-right">
          <Background gap={22} size={1} />
          <Controls showInteractive={false} />
        </ReactFlow>
      </div>
    </section>
  );
}
