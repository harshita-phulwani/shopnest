import { useCallback, useEffect, useState } from "react";
import { staffApi as api } from "../api";
import { problemText } from "./staff";

/** Loads a resource now and, if asked, again every few seconds while the page is open. */
export function useLoad<T>(path: string, everyMs = 0) {
  const [data, setData] = useState<T | null>(null);
  const [error, setError] = useState("");
  const reload = useCallback(async () => {
    try {
      setData(await api.get<T>(path));
      setError("");
    } catch (e) {
      setError(problemText(e));
    }
  }, [path]);
  useEffect(() => {
    void reload();
    if (!everyMs) return;
    const timer = setInterval(() => void reload(), everyMs);
    return () => clearInterval(timer);
  }, [reload, everyMs]);
  return { data, error, reload, setData };
}
