import { create } from 'zustand';
import type { User } from '@supabase/supabase-js';
import { invoke, isTauri } from '@tauri-apps/api/core';
import { cloud, requireCloud, passwordError, supabaseUrl, supabaseKey } from './client';
export type AuthStatus = 'initializing' | 'signed-out' | 'signing-in' | 'authenticated' | 'refreshing' | 'offline' | 'expired' | 'recovery';
export const useAccount = create<{ status: AuthStatus; user: User | null; error: string | null }>(() => ({ status: cloud ? 'initializing' : 'signed-out', user: null, error: null }));
/** Turn a Supabase Auth error into a message that says what actually went wrong. */
export function explain(error: unknown, fallback: string): Error {
  const e = (error ?? {}) as { message?: string; code?: string; status?: number; name?: string };
  const code = e.code || '';
  const text = (e.message || '').toLowerCase();
  if (e.name === 'AuthRetryableFetchError' || text.includes('failed to fetch') || text.includes('network'))
    return new Error("Can't reach Hertix cloud. Check your internet connection and try again.");
  if (code === 'invalid_credentials' || text.includes('invalid login credentials'))
    return new Error("That email and password don't match an account.");
  if (code === 'email_not_confirmed' || text.includes('email not confirmed'))
    return new Error('Verify your email first. Enter the code we sent, or tap Resend code.');
  if (code === 'over_email_send_rate_limit' || code === 'over_request_rate_limit' || e.status === 429)
    return new Error('Too many attempts. Wait a minute and try again.');
  if (code === 'email_address_not_authorized')
    return new Error("The Hertix project can't send email to this address yet (custom SMTP isn't set up).");
  if (code === 'signup_disabled' || text.includes('signups not allowed'))
    return new Error('New sign-ups are turned off for Hertix right now.');
  if (code === 'user_already_exists' || text.includes('already registered'))
    return new Error('An account with this email already exists. Sign in instead.');
  if (code === 'weak_password') return new Error(e.message || 'Choose a stronger password.');
  if (code === 'otp_expired' || text.includes('expired')) return new Error('That code has expired. Request a new one.');
  if (code === 'email_address_invalid' || text.includes('invalid email')) return new Error('Enter a valid email address.');
  return new Error(e.message ? `${fallback} (${e.message})` : fallback);
}
let generation = 0;
let started = false;
async function validate() {
  if (!cloud) return;
  const request = ++generation;
  try {
    const { data, error } = await cloud.auth.getUser();
    if (request !== generation) return;
    if (error) {
      // Retain only a user already validated in this running process when offline.
      const known = useAccount.getState().user;
      useAccount.setState({ status: !navigator.onLine && known ? 'offline' : 'expired', user: !navigator.onLine ? known : null, error: 'Session validation unavailable. Reconnect or sign in again.' });
      return;
    }
    useAccount.setState({ user: data.user, status: 'authenticated', error: null });
  } catch {
    if (request === generation) useAccount.setState({ status: 'expired', user: null, error: 'Secure session restoration failed.' });
  }
}
export function startAccount() {
  if (started || !cloud) return;
  started = true;
  cloud.auth.onAuthStateChange((event, session) => {
    if (!session || event === 'SIGNED_OUT') {
      generation++;
      useAccount.setState({ user: null, status: 'signed-out', error: null });
    } else if (event === 'PASSWORD_RECOVERY') {
      generation++;
      useAccount.setState({ user: session.user, status: 'recovery' });
    } else {
      useAccount.setState({ status: event === 'TOKEN_REFRESHED' ? 'refreshing' : 'initializing' });
      // Never await another auth API inside the SDK's auth lock.
      setTimeout(() => void validate(), 0);
    }
  });
  window.addEventListener('online', () => void validate());
}
export async function signIn(email: string, password: string) {
  useAccount.setState({ status: 'signing-in', error: null });
  const { error } = await requireCloud().auth.signInWithPassword({ email: email.trim(), password });
  if (error) { useAccount.setState({ status: 'signed-out' }); throw explain(error, 'Unable to sign in.'); }
  await validate();
}
export async function signUp(email: string, password: string, displayName: string) {
  const issue = passwordError(password);
  if (issue) throw new Error(issue);
  const { error } = await requireCloud().auth.signUp({ email: email.trim(), password, options: { data: { display_name: displayName.trim().slice(0, 100) } } });
  if (error) throw explain(error, 'Registration could not be completed.');
}
export async function sendCode(email: string, recovery: boolean) {
  const auth = requireCloud().auth;
  // Always present the same result for unknown and existing addresses.
  const { error } = recovery
    ? await auth.resetPasswordForEmail(email.trim())
    : await auth.resend({ type: 'signup', email: email.trim() });
  if (error) throw explain(error, 'The code could not be sent.');
}
export async function verifyCode(email: string, token: string, recovery: boolean) {
  const { error } = await requireCloud().auth.verifyOtp({ email: email.trim(), token: token.trim(), type: recovery ? 'recovery' : 'signup' });
  if (error) throw explain(error, 'This code could not be verified.');
}
export async function changePassword(password: string) {
  const issue = passwordError(password);
  if (issue) throw new Error(issue);
  const { error } = await requireCloud().auth.updateUser({ password });
  if (error) throw explain(error, 'Password update failed.');
  await validate();
}
export async function signOut(others = false) {
  const { error } = await requireCloud().auth.signOut({ scope: others ? 'others' : 'local' });
  if (error) throw new Error('Sign out could not be completed. Reconnect and retry.');
}

export type Provider = 'google' | 'github';
/** Loopback redirect; add it to Supabase Auth > URL Configuration > Redirect URLs. */
export const OAUTH_REDIRECT = 'http://127.0.0.1:47821/auth/callback';
const PROVIDER_NAMES: Record<Provider, string> = { google: 'Google', github: 'GitHub' };
let providerCache: Promise<Record<string, boolean>> | null = null;
/** Which OAuth providers the Supabase project has switched on (public endpoint). */
export function enabledProviders(): Promise<Record<string, boolean>> {
  if (!cloud) return Promise.resolve({});
  providerCache ??= fetch(`${supabaseUrl}/auth/v1/settings`, { headers: { apikey: supabaseKey } })
    .then((r) => (r.ok ? r.json() : Promise.reject(new Error(String(r.status)))))
    .then((body: { external?: Record<string, boolean> }) => body.external ?? {})
    .catch((e) => { providerCache = null; throw e; });
  return providerCache;
}
export async function signInWithProvider(provider: Provider) {
  const auth = requireCloud().auth;
  // Never send people to a raw "provider is not enabled" page in the browser.
  const enabled = await enabledProviders().catch(() => null);
  if (enabled && !enabled[provider]) throw new Error(`${PROVIDER_NAMES[provider]} sign-in isn't enabled for Hertix yet. Use email instead.`);
  useAccount.setState({ status: 'signing-in', error: null });
  try {
    if (!isTauri()) {
      const { error } = await auth.signInWithOAuth({ provider });
      if (error) throw error;
      return;
    }
    const { data, error } = await auth.signInWithOAuth({ provider, options: { redirectTo: OAUTH_REDIRECT, skipBrowserRedirect: true } });
    if (error || !data.url) throw new Error('This sign-in option is not enabled for the Hertix project yet.');
    const params = new URLSearchParams(await invoke<string>('account_oauth_start', { url: data.url }));
    const failure = params.get('error_description') || params.get('error');
    if (failure) throw new Error(failure.replace(/\+/g, ' '));
    const code = params.get('code');
    if (!code) throw new Error('Sign-in was cancelled.');
    const exchanged = await auth.exchangeCodeForSession(code);
    if (exchanged.error) throw new Error('Sign-in could not be completed. Try again.');
    await validate();
  } catch (e) {
    useAccount.setState({ status: 'signed-out' });
    throw e instanceof Error ? e : new Error('Sign-in failed.');
  }
}
export async function sendSignInCode(email: string) {
  // Same response for known and unknown addresses; never creates accounts here.
  const { error } = await requireCloud().auth.signInWithOtp({ email: email.trim(), options: { shouldCreateUser: false } });
  // An unknown address is reported like success so accounts can't be probed.
  if (error && error.code !== 'otp_disabled' && error.code !== 'user_not_found') throw explain(error, 'The sign-in code could not be sent.');
}
export async function verifySignInCode(email: string, token: string) {
  const { error } = await requireCloud().auth.verifyOtp({ email: email.trim(), token: token.trim(), type: 'email' });
  if (error) throw explain(error, 'This code could not be verified.');
  await validate();
}
