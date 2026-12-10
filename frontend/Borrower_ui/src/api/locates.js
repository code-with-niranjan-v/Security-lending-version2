import { request } from './client'

const url = value => encodeURIComponent(value)

export const locates = {
  list: () => request.get('/locates'),
  submit: (body, idempotencyKey) => request.post('/locates', body, idempotencyKey),
  get: reference => request.get(`/locates/${url(reference)}`),
  reservation: reference => request.get(`/locates/${url(reference)}/lendora-reservation`),
  lendoraLoan: reference => request.get(`/locates/${url(reference)}/lendora-reservation/loan`),
  submitLendoraLoan: (reference, body) => request.post(`/locates/${url(reference)}/lendora-reservation/loan`, body),
  lendoraReturns: reference => request.get(`/locates/${url(reference)}/lendora-reservation/loan/returns`),
  submitLendoraReturn: (reference, quantity, key) =>
    request.post(`/locates/${url(reference)}/lendora-reservation/loan/returns`, { quantity }, key),
  reserve: (reference, quantity) => request.post(`/locates/${url(reference)}/lendora-reservation`, { quantity }),
}
