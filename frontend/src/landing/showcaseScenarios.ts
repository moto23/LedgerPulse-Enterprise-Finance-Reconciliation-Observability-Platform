import { CreditCard, FileText, Landmark, RotateCcw } from 'lucide-react';

type Snapshot = { title: string; time: string; selected: string; detail: string; values: [string, string][] };
const captured = (before: string, after: string, extra: string): Snapshot['values'] =>
  [['Captured before', before], ['Captured after', after], ['Extra captured', extra]];

// Fixed illustrative snapshots. The authenticated simulator supplies real case projections.
export const showcase = {
  DUPLICATE_PAYMENT: {
    title: 'Duplicate payment', graph: 'One order, two captures and two linked settlements',
    nodes: [
      ['Order', 'order', 0, 'USD 120.50', FileText],
      ['Payment 01', 'payment-one', 1, 'USD 120.50', CreditCard],
      ['Payment 02', 'payment-two', 2, 'USD 120.50', CreditCard],
      ['Settlement 01', 'settlement-one', 3, 'USD 120.50', Landmark],
      ['Settlement 02', 'settlement-two', 3, 'USD 120.50', Landmark]
    ],
    events: [
      { title: 'Order placed', time: '10:00', selected: 'Order', detail: 'One order expects a single capture.', values: captured('USD 0.00', 'USD 0.00', 'USD 0.00') },
      { title: 'First capture', time: '10:01', selected: 'Payment 01', detail: 'The first capture matches the order.', values: captured('USD 0.00', 'USD 120.50', 'USD 0.00') },
      { title: 'Second capture', time: '10:02', selected: 'Payment 02', detail: 'A second capture is linked to the same order.', values: captured('USD 120.50', 'USD 241.00', 'USD 120.50') },
      { title: 'Settlements', time: 'Later', selected: 'Settlements 01 and 02', detail: 'Both captures settle. The extra charge remains.', values: [['Settled', 'USD 241.00'], ['Extra captured', 'USD 120.50']] },
      { title: 'Reversal preview', time: 'Projected', selected: 'Reverse the duplicate', detail: 'Reverse the second capture and its linked settlement in the synthetic ledger. Execution requires independent approval.', values: [['Capture adjustment', 'USD −120.50'], ['Settlement adjustment', 'USD −120.50'], ['Projected mismatch', 'USD 0.00']] }
    ]
  },
  DUPLICATE_REFUND: {
    title: 'Refund mismatch', graph: 'One order and capture with two full refunds',
    nodes: [
      ['Order', 'order', 0, 'USD 120.50', FileText],
      ['Settled capture', 'payment-one', 1, 'USD 120.50', CreditCard],
      ['Refund 01', 'settlement-one', 2, 'USD 120.50', RotateCcw],
      ['Refund 02', 'settlement-two', 3, 'USD 120.50', RotateCcw]
    ],
    events: [
      { title: 'Order placed', time: '10:00', selected: 'Order', detail: 'This order has one expected capture.', values: [['Ordered', 'USD 120.50']] },
      { title: 'Capture settled', time: 'Day 2', selected: 'Settled capture', detail: 'One full capture settled.', values: [['Captured and settled', 'USD 120.50']] },
      { title: 'First refund', time: 'Day 3', selected: 'Refund 01', detail: 'One full refund offsets the captured amount.', values: [['Refunded', 'USD 120.50'], ['Excess refund', 'USD 0.00']] },
      { title: 'Second refund', time: 'Day 4', selected: 'Refund 02', detail: 'Two full refunds exceed the single capture.', values: [['Refunded', 'USD 241.00'], ['Excess refund', 'USD 120.50']] },
      { title: 'Reversal preview', time: 'Projected', selected: 'Reverse the excess refund', detail: 'Reverse the second refund. The original settlement remains recorded. Execution requires independent approval.', values: [['Refund adjustment', 'USD −120.50'], ['Projected refunded', 'USD 120.50'], ['Projected mismatch', 'USD 0.00']] }
    ]
  },
  MISSING_SETTLEMENT: {
    title: 'Overdue settlement', graph: 'One order and capture with a missing settlement',
    nodes: [
      ['Order', 'order', 0, 'USD 120.50', FileText],
      ['Payment', 'payment-one', 1, 'USD 120.50', CreditCard],
      ['Settlement missing', 'settlement-one', 3, 'No record', Landmark]
    ],
    events: [
      { title: 'Order placed', time: 'Day 1', selected: 'Order', detail: 'The order has an expected settlement date.', values: [['Ordered', 'USD 120.50']] },
      { title: 'Capture recorded', time: 'Day 1', selected: 'Payment', detail: 'The provider capture is present.', values: [['Captured', 'USD 120.50']] },
      { title: 'Deadline passes', time: 'Day 3', selected: 'Settlement due', detail: 'The expected date and applicable grace period have passed.', values: [['Settlement record', 'Missing']] },
      { title: 'Overdue found', time: 'Day 4', selected: 'Settlement missing', detail: 'A new late settlement still misses the original deadline.', values: [['Financial outcome', 'Unresolved'], ['Monetary projection', 'Not applicable']] },
      { title: 'Waiver option', time: 'Administrative', selected: 'Administrative waiver', detail: 'An authorized manager may document the exception and close it administratively.', values: [['Financial outcome', 'Unresolved'], ['Corrective posting', 'None']] }
    ]
  }
} satisfies Record<string, { title: string; graph: string; nodes: [string, string, number, string, typeof FileText][]; events: Snapshot[] }>;

export type ShowcaseScenario = keyof typeof showcase;
