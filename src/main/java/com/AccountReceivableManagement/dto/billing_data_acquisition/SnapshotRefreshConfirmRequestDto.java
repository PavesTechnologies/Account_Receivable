package com.AccountReceivableManagement.dto.billing_data_acquisition;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Request body for {@code POST /api/v1/billing-snapshots/{id}/refresh}: the user's confirmation of a
 * previewed refresh.
 *
 * <p>The token comes from {@link SnapshotRefreshPreviewDto#getConfirmationToken()} and is what makes this an
 * explicit confirmation rather than a blind re-acquire: it is accepted only while the source systems still
 * produce exactly the outcome that was previewed.</p>
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SnapshotRefreshConfirmRequestDto {

    @NotBlank(message = "confirmationToken is required; call the refresh preview first")
    @Size(max = 128, message = "confirmationToken must be at most 128 characters")
    private String confirmationToken;
}
