export type Locale = "en" | "hi" | "hinglish";

export type RefundStatus =
  | "IN_REVIEW"
  | "APPROVED_PROCESSING"
  | "PROCESSING"
  | "CHECKING"
  | "ISSUED"
  | "REJECTED"
  | "CANCELLED"
  | "FAILED";

export interface Refund {
  rid: string;
  orderId: string;
  amountPaise: number;
  status: RefundStatus;
  ticketRef: string | null;
  nextReviewAt: string | null;
  canWithdraw: boolean;
  createdAt: string;
  updatedAt: string;
}

export interface Unit {
  alias: string;
  titleEn: string;
  titleHi: string;
  category: string;
  netPaise: number;
  refundedPaise: number;
  heldPaise: number;
}

export type OrderStatus = "PAID" | "SHIPPED" | "DELIVERED" | "CANCELLED";

export interface Order {
  id: string;
  status: OrderStatus;
  placedAt: string;
  deliveredAt: string | null;
  lastUpdateAt: string;
  paidPaise: number;
  refundedPaise: number;
  units: Unit[];
  refunds: Refund[];
}

export interface Citation {
  document: string;
  section: string;
  version: string;
  text: string;
}

export interface Card {
  quoteRef: string;
  orderId: string;
  lines: { alias: string; titleEn: string; titleHi: string; amountPaise: number }[];
  amountPaise: number;
  reason: string;
  mayNeedReview: boolean;
  citation: Citation | null;
  expiresAt: string;
  confirmationRef: string;
  idempotencyKey: string;
}

export interface Outcome {
  code: string;
  refund: Refund | null;
}

export type Ui =
  | { type: "menu" | "topics"; options: string[] }
  | { type: "reasons"; options: string[]; suggested: string | null }
  | {
      type: "orders";
      options: { id: string; status: OrderStatus; placedAt: string; paidPaise: number; titleEn: string; titleHi: string; more: number }[];
    }
  | { type: "units"; options: { alias: string; titleEn: string; titleHi: string; remainingPaise: number }[] }
  | { type: "order_actions"; order: string }
  | { type: "quote"; quoteRef: string }
  | { type: "amount" };

export interface ChatMessage {
  text: string;
  citation?: Citation | null;
}

export interface ChatReply {
  conversationId: string;
  version: number;
  messages: ChatMessage[];
  ui: Ui | null;
  locale: Locale;
  fallback: boolean;
}

export interface ChatEvent {
  type: "start" | "menu" | "order" | "units" | "reason" | "amount" | "topic" | "human";
  value?: string;
  values?: string[];
}
