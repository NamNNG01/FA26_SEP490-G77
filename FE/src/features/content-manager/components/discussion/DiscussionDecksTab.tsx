import React, { type FormEvent } from "react";
import { Badge } from "@/components/ui/Badge";
import { Button } from "@/components/ui/Button";
import { Modal } from "@/components/ui/Modal";
import { Pagination } from "@/components/ui/Pagination";
import { SearchInput } from "@/components/common/SearchInput";
import { Select } from "@/components/ui/Select";
import { Icon } from "@/assets/icons";
import type {
  AdminCommunityDeckStatus,
  CommunityDeckModerationItem,
} from "@/services/managerDiscussion.service";
import { dateLabel, PAGE_SIZE } from "./discussionHelpers";

const DECK_STATUS_OPTIONS = [
  { label: "Public decks", value: "PUBLIC" },
  { label: "Hidden by moderation", value: "HIDDEN" },
  { label: "All community decks", value: "ALL" },
];

interface DiscussionDecksTabProps {
  status: AdminCommunityDeckStatus;
  onStatusChange: (v: AdminCommunityDeckStatus) => void;
  search: string;
  onSearchChange: (v: string) => void;
  decks: CommunityDeckModerationItem[];
  total: number;
  page: number;
  onPageChange: (p: number) => void;
  loading: boolean;
  busy: boolean;
  onRefresh: () => void;
  hideTarget: CommunityDeckModerationItem | null;
  hideReason: string;
  onOpenHide: (deck: CommunityDeckModerationItem) => void;
  onCloseHide: () => void;
  onHideReasonChange: (v: string) => void;
  onConfirmHide: (event: FormEvent) => void;
  onMuteOwner: (target: { userId: number; displayName: string; context?: string }) => void;
}

export function DiscussionDecksTab({
  status,
  onStatusChange,
  search,
  onSearchChange,
  decks,
  total,
  page,
  onPageChange,
  loading,
  busy,
  onRefresh,
  hideTarget,
  hideReason,
  onOpenHide,
  onCloseHide,
  onHideReasonChange,
  onConfirmHide,
  onMuteOwner,
}: DiscussionDecksTabProps) {
  return (
    <>
      <section className="card flex flex-wrap items-end justify-between gap-3 p-4">
        <div className="flex flex-wrap items-end gap-3">
          <div className="w-60">
            <Select
              label="Deck status"
              value={status}
              options={DECK_STATUS_OPTIONS}
              onChange={(value) => onStatusChange(value as AdminCommunityDeckStatus)}
            />
          </div>
          <div className="w-72">
            <SearchInput
              value={search}
              onChange={(event) => onSearchChange(event.target.value)}
              placeholder="Search community decks…"
            />
          </div>
        </div>
        <Button
          size="sm"
          variant="ghost"
          icon={<Icon.RefreshCw className="h-4 w-4" />}
          onClick={onRefresh}
        >
          Refresh
        </Button>
      </section>

      {loading ? (
        <div className="card p-8 text-center text-sm text-content-subtle">
          Loading community flashcard decks…
        </div>
      ) : decks.length === 0 ? (
        <div className="card p-8 text-center text-sm text-content-subtle">
          No community flashcard decks match this filter.
        </div>
      ) : (
        <section className="space-y-3">
          {decks.map((d) => {
            const isHidden = d.reviewStatus === "REJECTED";
            return (
              <article key={d.deckId} className="card space-y-2.5 p-4">
                <div className="flex flex-wrap items-start justify-between gap-3">
                  <div className="space-y-1">
                    <div className="flex flex-wrap items-center gap-2">
                      <Badge variant={isHidden ? "danger" : "success"}>
                        {isHidden ? "Hidden" : "Public"}
                      </Badge>
                      <Badge variant="info">{d.mode}</Badge>
                      <span className="text-xs text-content-subtle">
                        Owner: <strong className="font-medium text-content">{d.ownerName}</strong> ·{" "}
                        {d.cardCount} {d.cardCount === 1 ? "card" : "cards"}
                        {d.courseTitle ? ` · ${d.courseTitle}` : ""}
                        {d.updatedAt ? ` · Updated ${dateLabel(d.updatedAt)}` : ""}
                      </span>
                    </div>
                    <h3 className="text-sm font-semibold text-content">{d.title}</h3>
                  </div>

                  <div className="flex flex-wrap gap-2">
                    <Button
                      size="sm"
                      variant="outline"
                      disabled={busy}
                      onClick={() =>
                        onMuteOwner({
                          userId: d.ownerId,
                          displayName: d.ownerName,
                          context: `Owner of community deck "${d.title}"`,
                        })
                      }
                    >
                      Mute owner
                    </Button>
                    {!isHidden && (
                      <Button
                        size="sm"
                        variant="danger"
                        disabled={busy}
                        onClick={() => onOpenHide(d)}
                      >
                        Hide deck
                      </Button>
                    )}
                  </div>
                </div>

                {d.description && (
                  <p className="rounded-lg bg-surface-muted p-3 text-sm text-content-secondary">
                    {d.description}
                  </p>
                )}

                {isHidden && d.reviewNote && (
                  <p className="text-sm text-danger">Moderation reason: {d.reviewNote}</p>
                )}
              </article>
            );
          })}
          <div className="card">
            <Pagination
              page={page + 1}
              total={total}
              perPage={PAGE_SIZE}
              onChange={(value) => onPageChange(value - 1)}
              unit="decks"
            />
          </div>
        </section>
      )}

      <Modal
        open={!!hideTarget}
        onClose={() => {
          if (!busy) onCloseHide();
        }}
        title="Hide community flashcard deck"
        size="md"
        footer={
          <>
            <Button variant="outline" onClick={onCloseHide} disabled={busy}>
              Cancel
            </Button>
            <Button
              form="hide-community-deck-form"
              type="submit"
              variant="danger"
              disabled={busy || hideReason.trim().length < 5}
              loading={busy}
            >
              Confirm hide
            </Button>
          </>
        }
      >
        <form id="hide-community-deck-form" onSubmit={onConfirmHide} className="space-y-4">
          {hideTarget && (
            <div className="rounded-lg border border-line bg-surface-muted p-3 text-sm text-content-secondary">
              Hiding <strong className="font-semibold text-content">{hideTarget.title}</strong> by{" "}
              <strong className="font-semibold text-content">{hideTarget.ownerName}</strong>. Peers
              will lose access immediately and the owner will not be able to re-publish this deck.
            </div>
          )}
          <label className="grid gap-1.5 text-sm font-medium text-content">
            Moderation reason
            <textarea
              autoFocus
              maxLength={500}
              rows={3}
              value={hideReason}
              onChange={(event) => onHideReasonChange(event.target.value)}
              className="rounded-lg border border-line bg-surface p-3 text-sm font-normal text-content placeholder:text-content-subtle focus:border-danger focus:outline-none focus:ring-2 focus:ring-danger/20"
              placeholder="Explain why this community flashcard deck is being hidden (at least 5 characters)..."
            />
          </label>
          <p className="text-right text-xs text-content-subtle">{hideReason.length}/500</p>
        </form>
      </Modal>
    </>
  );
}
