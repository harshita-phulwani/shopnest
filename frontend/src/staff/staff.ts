import { ApiError } from "../api";

export interface Me {
  id: string;
  name: string;
  roles: string[];
  steppedUp: boolean;
  csrfToken: string;
}

export interface Ticket {
  id: string;
  rid: string;
  customer: string;
  orderId: string;
  reason: string;
  routeReason: string;
  amountPaise: number;
  lines: {
    title: string;
    category: string;
    evidence: string;
    activated: boolean | null;
    amountPaise: number;
    unitPaidPaise: number;
    unitRefundedPaise: number;
  }[];
  deliveredAt: string | null;
  createdAt: string;
  expiresAt: string;
  version: number;
  votes: number;
  requiredVotes: number;
}

export interface SupportCase {
  id: string;
  kind: string;
  customer: string;
  orderId: string;
  reasonCode: string;
  locale: string;
  state: string;
  createdAt: string;
}

export interface Control {
  paymentsEnabled: boolean;
  controlEpoch: number;
  policyEpoch: number;
  policyDirty: boolean;
  resumeRequestedBy: string | null;
  unresolved: number;
  waitingToSend: number;
  oldestUnresolvedSeconds: number;
  unassignedTickets: number;
}

export interface Release {
  version: string;
  rules: {
    directPaise: number;
    capPaise: number;
    windowSeconds: number;
    returnWindowDays: number;
    nonReturnableCategories: string[];
  };
  sections: { id: string; document: string; section: string; topic: string; effectiveAt: string; text: Record<string, string> }[];
}

export interface ReleaseRow {
  version: string;
  state: string;
  digest: string;
  release: Release;
  approvedBy: string[];
}

export interface AuditRow {
  seq: number;
  at: string;
  phase: string;
  actor: string;
  action: string;
  orderId: string | null;
  rid: string | null;
  decision: string | null;
  reason: string | null;
  detail: string;
}

/** Turns a code such as ABOVE_DIRECT_LIMIT into "Above direct limit". */
export function words(code: string | null): string {
  if (!code) return "";
  const text = code.replaceAll("_", " ").toLowerCase();
  return text.charAt(0).toUpperCase() + text.slice(1);
}

const PROBLEMS: Record<string, string> = {
  OFFLINE: "Can't reach the server. Check your connection and try again.",
  ROLE_REQUIRED: "Your account doesn't have the role for this.",
  CODE_NOT_ACCEPTED: "That code wasn't accepted. Each code works once, so wait for the next one.",
  TOO_MANY_REQUESTS: "Too many attempts. Wait a minute, then try again.",
  WRONG_CREDENTIALS: "That user name and password don't match.",
  TICKET_CLOSED: "This ticket was already decided or has expired.",
  CHALLENGE_NOT_USABLE: "The ticket changed while you were reading it. Review it again before you vote.",
  ALREADY_VOTED: "You have already voted on this ticket.",
  NOT_ASSIGNED: "This ticket isn't assigned to you.",
  PAYMENTS_OFF: "Payments are stopped, so approvals are on hold. You can still reject.",
  POLICY_UNAVAILABLE: "The policy source is being changed. Try again once a release is active.",
  SECOND_PERSON_REQUIRED: "You already approved this release. A different person has to give the second approval.",
  VERSION_EXISTS: "That version number is already used by a different release.",
  LIMIT_OUT_OF_RANGE: "Those limits are above the fixed ceiling or don't fit together.",
  UNKNOWN_ORDER: "There is no order with that number.",
};

export function problemText(error: unknown): string {
  const code = error instanceof ApiError ? error.code : "";
  if (code.startsWith("QUARANTINED_SECTION")) return `The text of ${code.split(" ")[1]} looks like it isn't written for customers.`;
  return PROBLEMS[code] ?? "That didn't work. Try again.";
}
