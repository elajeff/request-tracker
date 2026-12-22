export type RequestStatus = "NEW" | "IN_PROGRESS" | "RESOLVED";
export type RequestPriority = "LOW" | "MEDIUM" | "HIGH";

export interface ServiceRequest {
  id: string;
  title: string;
  description: string;
  status: RequestStatus;
  priority: RequestPriority;
  createdAt: string;
  // Missing from backends without response times, which still answer during a rollout.
  respondBy?: string;
  firstResponseAt?: string | null;
  urgent?: boolean;
  assignee: string | null;
  assigneeId: string | null;
  assigneeActive: boolean | null;
  requester: string | null;
}

export interface RequestHistoryEntry {
  id: number;
  field: string;
  oldValue: string | null;
  newValue: string | null;
  changedAt: string;
  actorUsername: string | null;
}

export interface RequestComment {
  id: number;
  body: string;
  createdAt: string;
  authorUsername: string;
}

export interface Page<T> {
  items: T[];
  nextCursor: string | null;
}

export interface RequestCounts {
  total: number;
  newCount: number;
  inProgressCount: number;
  resolvedCount: number;
}

export interface RequestQueuePage extends Page<ServiceRequest> {
  counts: RequestCounts;
}

export interface SupportStaff {
  id: string;
  name: string;
  active: boolean;
}
export type Api = <T>(path: string, options?: RequestInit) => Promise<T>;
export type Role = "REQUESTER" | "SUPPORT";
export interface Account {
  id: string;
  username: string;
  role: Role;
  enabled: boolean;
  // Missing from backends without account emails, which still answer during a rollout.
  email?: string | null;
  /** Only the account list sends this. Demo mode doesn't let anyone change these accounts. */
  locked?: boolean;
}
export interface SessionView {
  user: { id: string; username: string; role: Role } | null;
  csrfToken: string;
  csrfHeaderName: string;
  demoPassword: string | null;
}

/** One change to a request, sent by the parts of its card. */
export interface SaveRequest {
  /** Gets focus if the save removes or disables the button that was pressed. */
  control: HTMLElement | null;
  path: string;
  method: string;
  body: object;
  /** The fields this change may update on the card. */
  fields: (updated: ServiceRequest) => Partial<ServiceRequest>;
  message: string;
  onSaved: () => void;
}
