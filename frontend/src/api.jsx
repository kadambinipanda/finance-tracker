import { createContext, useCallback, useContext, useEffect, useState } from 'react';

const Session = createContext(null);
const base = '/api/v1';

export function endpoint(path, params = {}) {
  const search = new URLSearchParams();
  Object.entries(params).forEach(([key, value]) => {
    if (value !== null && value !== undefined && value !== '') search.set(key, value);
  });
  return search.size ? path + '?' + search : path;
}

async function request(path, { token, method = 'GET', body, signal } = {}) {
  const headers = { Accept: 'application/json, application/problem+json' };
  if (token) headers.Authorization = 'Bearer ' + token;
  const multipart = body instanceof FormData;
  if (body !== undefined && !multipart) headers['Content-Type'] = 'application/json';
  const response = await fetch(base + path, {
    method, headers, signal, body: multipart ? body : JSON.stringify(body),
  });
  if (response.status === 204) return null;
  const data = await response.json().catch(() => null);
  if (!response.ok) {
    const fields = data?.errors ? Object.values(data.errors).filter(Boolean).join(' ') : '';
    const error = new Error(fields || data?.detail || 'The request could not be completed.');
    error.status = response.status;
    throw error;
  }
  return data;
}

export function SessionProvider({ children }) {
  const [session, setSession] = useState(null);
  const signOut = useCallback(() => setSession(null), []);
  const api = useCallback(async (path, options) => {
    try {
      return await request(path, { ...options, token: session?.token });
    } catch (error) {
      if (error.status === 401 && session && !path.startsWith('/auth/')) signOut();
      throw error;
    }
  }, [session, signOut]);

  const signIn = useCallback(async (input) => {
    const result = await request('/auth/login', { method: 'POST', body: input });
    setSession(result);
  }, []);
  return <Session.Provider value={{ session, signIn, signOut, api }}>{children}</Session.Provider>;
}

export function useSession() {
  return useContext(Session);
}

export function useRemote(path, initial = null) {
  const { api } = useSession();
  const [state, setState] = useState({ data: initial, loading: Boolean(path), error: '' });
  const [revision, setRevision] = useState(0);
  const refresh = useCallback(() => setRevision((value) => value + 1), []);

  useEffect(() => {
    if (!path) return undefined;
    const controller = new AbortController();
    setState((previous) => ({ ...previous, loading: true, error: '' }));
    api(path, { signal: controller.signal }).then((data) => {
      if (!controller.signal.aborted) setState({ data, error: '', loading: false });
    }).catch((error) => {
      if (!controller.signal.aborted) setState((previous) => ({ ...previous, loading: false, error: error.message }));
    });
    return () => controller.abort();
  }, [path, revision, api]);

  return { ...state, refresh };
}

export function useCatalog(path) {
  const { api } = useSession();
  const [items, setItems] = useState([]);
  const [error, setError] = useState('');
  const [loading, setLoading] = useState(true);
  const [revision, setRevision] = useState(0);
  useEffect(() => {
    const controller = new AbortController();
    setLoading(true);
    async function load() {
      const results = [];
      let page = 0;
      let total;
      do {
        const result = await api(endpoint(path, { page, size: 100 }), { signal: controller.signal });
        results.push(...result.items);
        total = result.items.length ? result.total : results.length;
        page += 1;
      } while (results.length < total && !controller.signal.aborted);
      if (!controller.signal.aborted) {
        setItems(results);
        setError('');
      }
    }
    load().catch((failure) => {
      if (!controller.signal.aborted) setError(failure.message);
    }).finally(() => {
      if (!controller.signal.aborted) setLoading(false);
    });
    return () => controller.abort();
  }, [api, path, revision]);
  return { items, error, loading, refresh: () => setRevision((value) => value + 1) };
}
