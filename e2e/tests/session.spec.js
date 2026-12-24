import { test, expect } from '@playwright/test';
import {
  api, createRequest, expand, holdResponse, loginApi, loginUi, logoutApi, requestCard, submitSignIn,
} from './auth.js';

test('requester owns persisted details and history while support alone manages the request', async ({ page, request }) => {
  await loginApi(request);
  await loginUi(page, 'REQUESTER');
  await expect(page.getByText('Manage support staff', { exact: true })).toBeHidden();
  await expect(page.getByRole('combobox', { name: 'Filter by assigned staff' })).toBeHidden();
  const form = page.getByRole('complementary', { name: 'Create request' });
  await expect(form.getByRole('combobox', { name: 'Priority', exact: true })).toBeHidden();
  const created = await createRequest(page, 'e2e-private requester', 'Requester details');
  const card = requestCard(page, created.title);
  await expect(card).toContainText('Requester details');
  await expect(card).not.toContainText('Requested by');
  await expand(card);
  await expect(card.getByRole('combobox')).toHaveCount(0);
  await card.getByRole('button', { name: `Edit details for ${created.title}` }).click();
  await card.getByRole('textbox', { name: 'Description', exact: true }).fill('Edited requester details');
  await card.getByRole('button', { name: 'Save changes' }).click();
  await expect(card).toContainText('Edited requester details');
  await page.reload();
  await expect(card).toContainText('Edited requester details');
  await expand(card);
  await api(request, 'PATCH', `/api/requests/${created.id}/status`, { status: 'IN_PROGRESS' });
  await page.getByRole('button', { name: 'Refresh', exact: true }).click();
  await expect(card.getByRole('button', { name: `Edit details for ${created.title}` })).toHaveCount(0);
  await card.getByText('Change history', { exact: true }).click();
  const history = card.getByRole('list', { name: `Change history for ${created.title}` });
  await expect(history.getByRole('listitem').getByRole('paragraph')).toHaveText([
    'New → In progress', 'Requester details → Edited requester details', `Created: ${created.title}`,
  ]);
  await expect(history.getByText(/status · e2e-support/)).toBeVisible();
  await expect(history.getByText(/description · e2e-requester/)).toBeVisible();
  // Loading the staff list would be refused for a requester and show an error here.
  await expect(page.locator('.queue-messages')).toBeEmpty();
  await page.getByRole('button', { name: 'Sign out' }).click();
  await expect(page.getByRole('heading', { name: 'Sign in', exact: true })).toBeVisible();
  await loginUi(page, 'OTHER');
  await expect(requestCard(page, created.title)).toHaveCount(0);
});

test('a requester reopens a resolved request with a reason or without one', async ({ page, request }) => {
  await loginApi(request);
  await loginUi(page, 'REQUESTER');
  const created = await createRequest(page, 'e2e-reopen requester');
  const card = requestCard(page, created.title);
  const resolve = async () => {
    for (const status of ['IN_PROGRESS', 'RESOLVED']) {
      await api(request, 'PATCH', `/api/requests/${created.id}/status`, { status });
    }
    await page.getByRole('button', { name: 'Refresh', exact: true }).click();
    await card.getByText('Reopen request', { exact: true }).click();
  };
  await expand(card);
  await expect(card.getByText('Reopen request', { exact: true })).toHaveCount(0);
  await card.getByText('Comments', { exact: true }).click();
  await expect(card.getByText('No comments yet.')).toBeVisible();

  await resolve();
  await card.getByRole('textbox', { name: 'Why does it need reopening?' }).fill('It broke again');
  await card.getByRole('button', { name: 'Reopen with this reason' }).click();
  await expect(card.locator('.pill.status-new')).toBeVisible();
  await expect(card.getByRole('list', { name: `Comments on ${created.title}` })).toContainText('It broke again');
  await expect(card.getByRole('button', { name: `Edit details for ${created.title}` })).toBeFocused();

  await resolve();
  await expect(card.getByRole('textbox', { name: 'Why does it need reopening?' })).toHaveValue('');
  await card.getByRole('button', { name: 'Reopen, no reason provided' }).click();
  await expect(card.locator('.pill.status-new')).toBeVisible();
  await expect(card.getByRole('list', { name: `Comments on ${created.title}` }).getByRole('listitem')).toHaveCount(1);
});

test('invalidated server session clears private content and permits a fresh login', async ({ page }) => {
  await loginUi(page, 'REQUESTER');
  await logoutApi(page.request);
  await page.getByRole('button', { name: 'Refresh', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'Sign in', exact: true })).toBeVisible();
  await expect(page.getByText('Your session ended. Sign in again.', { exact: true })).toBeVisible();
  await expect(page.getByText('API unavailable', { exact: true })).toHaveCount(0);
  await expect(page.getByRole('article')).toHaveCount(0);
  await page.route('**/api/requests?*', () => {});
  await submitSignIn(page, 'e2e-support');
  await expect(page.getByText('Manage support staff', { exact: true })).toBeVisible();
  await expect(page.getByText('API unavailable', { exact: true })).toHaveCount(0);
});

test('signing in or out in one tab changes the user in the others', async ({ page, context }) => {
  await loginUi(page, 'REQUESTER');
  const second = await context.newPage();
  await second.goto('/');
  await second.getByRole('button', { name: 'Sign out' }).click();
  await expect(page.getByRole('heading', { name: 'Sign in', exact: true })).toBeVisible();
  await submitSignIn(second, 'e2e-support');
  await expect(page.locator('.signed-in')).toContainText('e2e-support');
});

test('text typed before the session ended comes back only for the same user', async ({ page }) => {
  await loginUi(page, 'REQUESTER');
  const form = page.getByRole('complementary', { name: 'Create request' });
  const title = form.getByRole('textbox', { name: /^Title/ });
  const description = form.getByRole('textbox', { name: /^Description/ });
  const typeThenLoseSession = async () => {
    await title.fill('e2e-unsent title');
    await description.fill('Unsent description');
    await logoutApi(page.request);
    await form.getByRole('button', { name: 'Create request', exact: true }).click();
    await expect(page.getByText('Your session ended. Sign in again.', { exact: true })).toBeVisible();
  };
  // loginUi reloads the page, which drops unsent text for everyone.
  const signInAgain = async username => {
    await submitSignIn(page, username);
    await expect(page.locator('.signed-in')).toContainText(username);
  };

  await typeThenLoseSession();
  await signInAgain('e2e-requester');
  await expect(title).toHaveValue('e2e-unsent title');
  await expect(description).toHaveValue('Unsent description');

  await page.getByRole('button', { name: 'Sign out' }).click();
  await signInAgain('e2e-requester');
  await expect(title).toHaveValue('');

  await typeThenLoseSession();
  await signInAgain('e2e-other');
  await expect(title).toHaveValue('');
  await expect(description).toHaveValue('');
});

test('a wrong password clears the password and keeps the username', async ({ page }) => {
  await page.goto('/');
  await submitSignIn(page, 'e2e-support', 'not-the-password');
  await expect(page.getByText('Invalid username or password', { exact: true })).toBeVisible();
  await expect(page.getByRole('textbox', { name: 'Username', exact: true })).toHaveValue('e2e-support');
  await expect(page.getByLabel('Password', { exact: true })).toHaveValue('');
});

test('the sign-in page says when the backend is slow to answer', async ({ page }) => {
  let answer;
  const held = new Promise(resolve => { answer = resolve; });
  await page.route('**/api/session', async route => {
    await held;
    await route.continue();
  });
  await page.goto('/');
  await expect(page.getByText(/^Still connecting/)).toBeVisible();
  await expect(page.getByRole('button', { name: 'Sign in', exact: true })).toBeDisabled();
  answer();
  await expect(page.getByText('Enter your username and password.', { exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Sign in', exact: true })).toBeEnabled();
});

test('the sign-in page drops the connection error once it reconnects', async ({ page }) => {
  await page.route('**/api/session', route => route.abort());
  await page.goto('/');
  await expect(page.getByText('Could not connect. Use Retry connection.', { exact: true })).toBeVisible();
  await page.unroute('**/api/session');
  await page.getByRole('button', { name: 'Retry connection' }).click();
  await expect(page.getByText('Enter your username and password.', { exact: true })).toBeVisible();
});

test('signing in works on a page that was open longer than its session', async ({ page }) => {
  await page.goto('/');
  await expect(page.getByRole('button', { name: 'Sign in', exact: true })).toBeEnabled();
  await page.context().clearCookies();
  const session = await holdResponse(page, '**/api/session', { times: 1 });
  await submitSignIn(page, 'e2e-support');
  await expect(page.getByText(/^Still connecting/)).toBeVisible();
  session.release();
  await expect(page.locator('.signed-in')).toContainText('e2e-support');
});

test('the public route does not expose actuator endpoints', async ({ request }) => {
  for (const path of ['/actuator/health', '/actuator/prometheus']) {
    expect((await request.get(path)).status(), path).toBe(404);
  }
});

test('nginx passes the request ID through to the backend', async ({ request }) => {
  const response = await request.get('/api/session', { headers: { 'X-Request-ID': 'e2e-trace-1' } });
  expect(response.headers()['x-request-id']).toBe('e2e-trace-1');
});

test('requester keeps an open edit form when support moves the request on', async ({ page, request }) => {
  await loginApi(request);
  await loginUi(page, 'REQUESTER');
  const created = await createRequest(page, 'e2e-draft kept', 'Original details');
  const card = requestCard(page, created.title);
  await expand(card);
  await card.getByRole('button', { name: `Edit details for ${created.title}` }).click();
  await card.getByRole('textbox', { name: 'Description', exact: true }).fill('Text typed before the status changed');
  await api(request, 'PATCH', `/api/requests/${created.id}/status`, { status: 'IN_PROGRESS' });
  await page.getByRole('button', { name: 'Refresh', exact: true }).click();
  await expect(card.getByText('In progress', { exact: true })).toBeVisible();
  await expect(card.getByRole('textbox', { name: 'Description', exact: true })).toHaveValue('Text typed before the status changed');
  await card.getByRole('button', { name: 'Cancel' }).click();
  await expect(card.getByRole('textbox', { name: 'Description', exact: true })).toHaveCount(0);
  await expect(card).toBeFocused();
});
