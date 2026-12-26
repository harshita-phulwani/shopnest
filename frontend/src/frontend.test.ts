import { describe, expect, it } from "vitest";
import { progress } from "./customer/RefundProgress";
import { minutesLeft, rupees } from "./format";
import { STRINGS, translator } from "./i18n";
import { withLimits } from "./staff/PolicyPage";
import type { RefundStatus } from "./types";

describe("money", () => {
  it("uses Indian grouping and shows paise only when there are any", () => {
    expect([50, 54000, 54050, 1800000, 12345678].map(rupees)).toEqual(["₹0.50", "₹540", "₹540.50", "₹18,000", "₹1,23,456.78"]);
  });
});

describe("refund progress", () => {
  it("reaches the last step only when the refund is issued", () => {
    const all: RefundStatus[] = ["IN_REVIEW", "APPROVED_PROCESSING", "PROCESSING", "CHECKING", "ISSUED", "REJECTED", "CANCELLED", "FAILED"];
    for (const reviewed of [true, false]) {
      const complete = all.filter((s) => {
        const { steps, done } = progress(s, reviewed);
        return done === steps.length;
      });
      expect(complete).toEqual(["ISSUED"]);
    }
  });
});

describe("translations", () => {
  it("keep the same placeholders in every language", () => {
    const fields = (text: string) => [...text.matchAll(/\{(\w+)\}/g)].map((m) => m[1]).sort();
    for (const key of Object.keys(STRINGS.en) as (keyof typeof STRINGS.en)[]) {
      expect(fields(STRINGS.hi[key]), key).toEqual(fields(STRINGS.en[key]));
      expect(fields(STRINGS.hinglish[key]), key).toEqual(fields(STRINGS.en[key]));
    }
    expect(translator("en")("slipConfirm", { amount: "₹540" })).toBe("Request ₹540");
  });
});

it("counts a slip as expired only when its time is up", () => {
  const end = "2026-12-04T10:10:00Z";
  expect(minutesLeft(end, Date.parse("2026-12-04T10:09:59Z"))).toBe(1);
  expect(minutesLeft(end, Date.parse(end))).toBe(0);
});

it("keeps customer text in step with new limits", () => {
  const release = {
    version: "v2.8",
    rules: { directPaise: 500000, capPaise: 1000000, windowSeconds: 86400, returnWindowDays: 30, nonReturnableCategories: [] },
    sections: [{ id: "refunds.review", document: "", section: "", topic: "refunds", effectiveAt: "", text: { en: "above ₹5,000." } }],
  };
  const next = withLimits(release, "v3.0", 4000, 30);
  expect(next.rules.directPaise).toBe(400000);
  expect(next.sections[0]?.text.en).toBe("above ₹4,000.");
});
